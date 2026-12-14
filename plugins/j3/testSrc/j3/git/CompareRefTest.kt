package j3.git

import j3.worktrees.git
import j3.worktrees.gitRepo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** Issue #46: Compare with Branch… lists the refs and reads the left side by the commit it names. */
class CompareRefTest {
  private val env = mapOf("GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_CONFIG_NOSYSTEM" to "1")

  private fun write(root: Path, path: String, text: String) {
    val file = root.resolve(path)
    Files.createDirectories(file.parent)
    Files.writeString(file, text)
  }

  private fun commit(repo: Path, message: String, date: String? = null) {
    git(repo, "add", "-A")
    if (date == null) git(repo, "commit", "-q", "-m", message)
    else {
      val builder = ProcessBuilder("git", "-c", "user.name=t", "-c", "user.email=t@example.invalid", "-c", "commit.gpgsign=false", "commit", "-q", "--allow-empty", "-m", message).directory(repo.toFile())
      builder.environment().putAll(env + mapOf("GIT_COMMITTER_DATE" to date, "GIT_AUTHOR_DATE" to date))
      check(builder.start().waitFor() == 0)
    }
  }

  private fun head(repo: Path, rev: String = "HEAD") = git(repo, "rev-parse", rev)

  /** A repository with `main`, `j3/x`, a remote `origin/main` and `origin/HEAD`, a light tag and an annotated one. */
  private fun repo(dir: Path): Path {
    val repo = gitRepo(dir.toRealPath().resolve("repo"))
    write(repo, "internal/pricing/feed.go", "func Load() {\n  r := read()\n}\n")
    commit(repo, "feed", date = "2020-01-01T00:00:00Z")
    git(repo, "update-ref", "refs/remotes/origin/main", head(repo))
    git(repo, "symbolic-ref", "refs/remotes/origin/HEAD", "refs/remotes/origin/main")
    git(repo, "tag", "v0.1.2")
    commit(repo, "later", date = "2030-01-01T00:00:00Z")
    git(repo, "-c", "user.name=t", "-c", "user.email=t@example.invalid", "tag", "-a", "v0.1.3", "-m", "v0.1.3")
    git(repo, "branch", "j3/x")
    return repo
  }

  @Test
  fun `the refs are read, an annotated tag by its commit, and the picker lists them in their groups`(@TempDir dir: Path) {
    val repo = repo(dir)
    val refs = readRefs(repo.toString(), env)!!
    val byName = refs.associateBy { it.full }
    assertEquals(RefKind.LOCAL, byName.getValue("refs/heads/main").kind)
    assertEquals(RefKind.REMOTE, byName.getValue("refs/remotes/origin/main").kind)
    assertEquals(head(repo), byName.getValue("refs/tags/v0.1.3").commit)
    assertEquals(head(repo, "HEAD~1"), byName.getValue("refs/tags/v0.1.2").commit)
    val rows = pickerRows(refs, current = "j3/x")
    assertEquals(listOf("j3/x", "main", "origin/main", "v0.1.3", "v0.1.2"), rows.map { it.ref.name })
    assertEquals(listOf("this folder's", null, null, null, null), rows.map { it.note })
    assertEquals(listOf("Branches", null, null, "Tags", null), rows.map { it.group })
  }

  @Test
  fun `the left side is the raw text of the file on the ref, by the commit read at the pick`(@TempDir dir: Path) {
    val repo = repo(dir)
    val main = readLeft(repo.toString(), "refs/heads/main", "internal/pricing/feed.go", "main", env)
    assertEquals(LeftSide.Text("func Load() {\n  r := read()\n}\n", head(repo, "main")), main)
    // The ref moved after the list: the left side names the new commit.
    write(repo, "internal/pricing/feed.go", "moved\n")
    commit(repo, "moved")
    assertEquals(LeftSide.Text("moved\n", head(repo, "main")), readLeft(repo.toString(), "refs/heads/main", "internal/pricing/feed.go", "main", env))
  }

  @Test
  fun `not on the ref, a folder there, a submodule there, and a ref that is gone`(@TempDir dir: Path) {
    val repo = repo(dir)
    assertEquals(LeftSide.Refused("new.go is not on main."), readLeft(repo.toString(), "refs/heads/main", "new.go", "main", env))
    assertEquals(LeftSide.Refused("main has a folder where pricing is."), readLeft(repo.toString(), "refs/heads/main", "internal/pricing", "main", env))
    git(repo, "update-index", "--add", "--cacheinfo", "160000,${head(repo)},libs/proto")
    // The entry alone: `add -A` would take it out again, as nothing lies at its path.
    git(repo, "commit", "-q", "-m", "submodule")
    assertEquals(LeftSide.Refused("main has a folder where proto is."), readLeft(repo.toString(), "refs/heads/main", "libs/proto", "main", env))
    // Gone: could not read, never "not on".
    assertEquals(LeftSide.Refused("j3 could not read feed.go on gone."), readLeft(repo.toString(), "refs/heads/gone", "internal/pricing/feed.go", "gone", env))
  }

  @Test
  fun `a branch named like an option is read as a ref`(@TempDir dir: Path) {
    val repo = repo(dir)
    git(repo, "update-ref", "refs/heads/-x", head(repo))
    assertTrue(readLeft(repo.toString(), "refs/heads/-x", "internal/pricing/feed.go", "-x", env) is LeftSide.Text)
    assertTrue(readRefs(repo.toString(), env)!!.any { it.name == "-x" && it.kind == RefKind.LOCAL })
  }

  @Test
  fun `a file that is not text, and a filter of the repository that would change the text`(@TempDir dir: Path) {
    val repo = repo(dir)
    Files.write(repo.resolve("blob.bin"), byteArrayOf(1, 0, 2))
    commit(repo, "bin")
    assertEquals(LeftSide.Refused("blob.bin is not text, so j3 shows no diff."), readLeft(repo.toString(), "refs/heads/main", "blob.bin", "main", env))
    val marker = dir.toRealPath().resolve("textconv.ran")
    val program = dir.toRealPath().resolve("conv.sh")
    Files.writeString(program, "#!/bin/sh\ntouch '$marker'\necho converted\n")
    program.toFile().setExecutable(true)
    write(repo, ".gitattributes", "*.go diff=conv filter=conv\n")
    git(repo, "config", "diff.conv.textconv", program.toString())
    git(repo, "config", "filter.conv.smudge", program.toString())
    assertEquals(LeftSide.Text("func Load() {\n  r := read()\n}\n", head(repo, "main")), readLeft(repo.toString(), "refs/heads/main", "internal/pricing/feed.go", "main", env))
    assertTrue(!Files.exists(marker))
  }

  @Test
  fun `a repository with no ref has none`(@TempDir dir: Path) {
    val repo = dir.toRealPath().resolve("empty")
    Files.createDirectories(repo)
    git(repo, "init", "-q", "-b", "main")
    assertEquals(emptyList<Ref>(), readRefs(repo.toString(), env))
  }

  @Test
  fun `Codex on issue 46 - a ref whose name is not text is left out, never read as another name`(@TempDir dir: Path) {
    val repo = repo(dir)
    // A packed ref can hold bytes that a file name on the disk cannot.
    val line = (head(repo) + " refs/heads/x").toByteArray() + byteArrayOf(0xff.toByte(), '\n'.code.toByte())
    val packed = repo.resolve(".git/packed-refs")
    Files.write(packed, (if (Files.exists(packed)) Files.readAllBytes(packed) else ByteArray(0)) + line)
    val refs = readRefs(repo.toString(), env)!!
    assertTrue(refs.any { it.name == "main" })
    assertTrue(refs.none { it.name.startsWith("x") }, refs.toString())
  }
}
