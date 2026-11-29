package j3.repos

import j3.withTempHome
import j3.worktrees.gitRepo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** The scan on a real disk, with a real git. */
class RepoDiskTest {
  private val environment = mapOf("GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_CONFIG_NOSYSTEM" to "1")

  /** Runs git as a person would. `protocol.file.allow` is given for this one command: the submodules of the test come from folders. */
  private fun git(dir: Path, vararg args: String): String {
    val command = listOf("git", "-c", "user.name=t", "-c", "user.email=t@example.invalid", "-c", "commit.gpgsign=false", "-c", "protocol.file.allow=always") + args
    val builder = ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true)
    builder.environment().putAll(environment)
    val process = builder.start()
    val output = process.inputStream.bufferedReader().readText().trimEnd()
    check(process.waitFor() == 0) { "git ${args.joinToString(" ")} failed: $output" }
    return output
  }

  /** `many/` with the repositories `backend` and `web`; `backend` has the submodule `libs/proto`, and `libs/later` that is not initialised. */
  private fun many(home: Path): Path {
    val real = home.toRealPath()
    val proto = gitRepo(real.resolve("sources/proto"))
    val later = gitRepo(real.resolve("sources/later"))
    val many = real.resolve("many")
    val backend = gitRepo(many.resolve("backend"))
    gitRepo(many.resolve("web"))
    git(backend, "submodule", "add", "-q", "--", proto.toString(), "libs/proto")
    git(backend, "submodule", "add", "-q", "--", later.toString(), "libs/later")
    git(backend, "commit", "-q", "-m", "two submodules")
    git(backend, "submodule", "deinit", "-q", "-f", "--", "libs/later")
    return many
  }

  @Test
  fun `a folder of two repositories, one with an initialised and an uninitialised submodule, is found whole`() = withTempHome { home ->
    val many = many(home)
    // What a scan passes over, and what it does not follow.
    gitRepo(many.resolve("node_modules/dep"))
    gitRepo(many.resolve("a/b/c/too-deep"))
    Files.createSymbolicLink(many.resolve("linked"), many.resolve("web"))
    val result = scanProject(many.toString(), environment)
    val p = many.toString()
    assertEquals(
      listOf(
        Repo("$p/backend", p, "backend", RepoKind.SIBLING),
        Repo("$p/backend/libs/proto", p, "backend/libs/proto", RepoKind.SUBMODULE, parent = "$p/backend"),
        Repo("$p/backend/libs/later", p, "backend/libs/later", RepoKind.SUBMODULE, parent = "$p/backend", initialised = false),
        Repo("$p/web", p, "web", RepoKind.SIBLING),
      ),
      result.repos,
    )
    assertFalse(result.capped)
    assertEquals(listOf("backend", "backend › libs/proto", "backend › libs/later", "web"), result.repos.map { repoLabel(it, result.repos) })
  }

  @Test
  fun `a repository without a gitmodules file is not asked about submodules`() = withTempHome { home ->
    val repo = gitRepo(home.toRealPath().resolve("plain"))
    assertEquals(null to null, readSubmodules(repo.toString(), repo.toString(), environment))
    assertEquals(listOf(Repo(repo.toString(), repo.toString(), "plain", RepoKind.SELF)), scanProject(repo.toString(), environment).repos)
  }

  @Test
  fun `a submodule whose folder is a link out of the project is not listed`() = withTempHome { home ->
    val many = many(home)
    val backend = many.resolve("backend")
    val outside = gitRepo(home.toRealPath().resolve("outside"))
    // The folder of the submodule gives way to a link to a repository outside the project.
    backend.resolve("libs/proto").toFile().deleteRecursively()
    Files.createSymbolicLink(backend.resolve("libs/proto"), outside)
    assertFalse(reachedWithoutLink(backend.toString(), "libs/proto"))
    assertTrue(reachedWithoutLink(backend.toString(), "libs/later"))
    val names = scanProject(many.toString(), environment).repos.map { it.name }
    assertEquals(listOf("backend", "backend/libs/later", "web"), names)
  }

  @Test
  fun `a folder is listed with its folders alone, and a folder that is gone gives nothing`() = withTempHome { home ->
    val dir = Files.createDirectories(home.resolve("x"))
    Files.createDirectories(dir.resolve("sub"))
    Files.writeString(dir.resolve("file.txt"), "")
    Files.createSymbolicLink(dir.resolve("link"), dir.resolve("sub"))
    assertEquals(
      setOf(Entry("sub", folder = true, link = false)),
      listFolder(dir.toString())?.toSet(),
    )
    assertNull(listFolder(home.resolve("gone").toString()))
  }

  @Test
  fun `only folders and the git entry of a folder are kept, and no more than the cap`() = withTempHome { home ->
    val dir = Files.createDirectories(home.resolve("wide"))
    for (i in 0 until 8) Files.createDirectories(dir.resolve("d$i"))
    for (i in 0 until 8) Files.writeString(dir.resolve("f$i.txt"), "")
    Files.writeString(dir.resolve(".git"), "gitdir: elsewhere\n")
    val all = listFolder(dir.toString())!!
    assertEquals(9, all.size)
    assertTrue(all.any { it.name == ".git" && !it.folder })
    assertEquals(3, listFolder(dir.toString(), maxEntries = 3)!!.size)
  }

  @Test
  fun `a gitmodules file that is a link, or too large, is not read`() = withTempHome { home ->
    val repo = gitRepo(home.toRealPath().resolve("r"))
    val outside = home.toRealPath().resolve("outside.txt")
    Files.writeString(outside, "[submodule \"x\"]\n\tpath = x\n")
    Files.createSymbolicLink(repo.resolve(".gitmodules"), outside)
    assertEquals(null to null, readSubmodules(repo.toString(), repo.toString(), environment))
    Files.delete(repo.resolve(".gitmodules"))
    assertNull(readBounded(outside, maxBytes = 10))
    assertEquals("[submodule \"x\"]\n\tpath = x\n", readBounded(outside, maxBytes = 1000))
  }

  @Test
  fun `git for a repository in a project is never a file of that project`() = withTempHome { home ->
    val many = many(home)
    // A program called git in the project, first on the search path: a scan must not start it.
    val bin = Files.createDirectories(many.resolve("bin"))
    val trap = bin.resolve("git")
    val ran = home.toRealPath().resolve("trap-ran")
    Files.writeString(trap, "#!/bin/sh\ntouch '$ran'\nexit 1\n")
    Files.setPosixFilePermissions(trap, java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"))
    val before = j3.git.searchPathForGit
    j3.git.searchPathForGit = "$bin:${System.getenv("PATH")}"
    try {
      scanProject(many.toString(), environment)
    }
    finally {
      j3.git.searchPathForGit = before
    }
    assertFalse(Files.exists(ran))
  }

  @Test
  fun `the git entry of a folder is seen also when the folder has more folders than are kept`() = withTempHome { home ->
    val dir = Files.createDirectories(home.resolve("full"))
    for (i in 0 until 6) Files.createDirectories(dir.resolve("a$i"))
    Files.createDirectories(dir.resolve(".git"))
    for (cap in 1..7) assertTrue(listFolder(dir.toString(), maxEntries = cap)!!.any { it.name == ".git" }, "cap $cap")
  }

  @Test
  fun `a gitmodules entry that is no plain file is not opened`() = withTempHome { home ->
    val dir = Files.createDirectories(home.resolve("pipe"))
    val pipe = dir.resolve(".gitmodules")
    check(ProcessBuilder("mkfifo", pipe.toString()).start().waitFor() == 0)
    // To open a pipe that nobody writes to waits without end: the answer comes at once.
    val asked = java.util.concurrent.CompletableFuture.supplyAsync { readBounded(pipe, 1000) }
    assertNull(asked.get(5, java.util.concurrent.TimeUnit.SECONDS))
  }
}
