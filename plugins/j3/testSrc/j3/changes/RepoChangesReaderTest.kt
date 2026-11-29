package j3.changes

import j3.repos.scanProject
import j3.withTempHome
import j3.worktrees.gitRepo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

class RepoChangesReaderTest {
  private val environment = mapOf("GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_CONFIG_NOSYSTEM" to "1")

  private fun git(dir: Path, vararg args: String): String {
    val command = listOf("git", "-c", "user.name=t", "-c", "user.email=t@example.invalid", "-c", "commit.gpgsign=false", "-c", "protocol.file.allow=always") + args
    val builder = ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true)
    builder.environment().putAll(environment)
    val process = builder.start()
    val output = process.inputStream.bufferedReader().readText().trimEnd()
    check(process.waitFor() == 0) { "git ${args.joinToString(" ")} failed: $output" }
    return output
  }

  private fun many(home: Path): Path {
    val real = home.toRealPath()
    val proto = gitRepo(real.resolve("sources/proto"))
    val many = real.resolve("many")
    val backend = gitRepo(many.resolve("backend"))
    gitRepo(many.resolve("web"))
    git(backend, "submodule", "add", "-q", "--", proto.toString(), "libs/proto")
    git(backend, "commit", "-q", "-m", "a submodule")
    return many
  }

  @Test
  fun `each repository of a folder is read by itself, and a file inside a submodule is a file of the submodule alone`() = withTempHome { home ->
    val many = many(home)
    val repos = scanProject(many.toString(), environment).repos
    Files.writeString(many.resolve("backend/server.kt"), "fun main() {}\n")
    Files.writeString(many.resolve("backend/libs/proto/README.md"), "changed\n")
    Files.writeString(many.resolve("web/README.md"), "changed too\n")
    val read = readRepoChanges(repos, ChangesReader(), environment = environment)
    assertEquals(listOf("backend", "backend/libs/proto", "web"), read.map { it.repo.name })
    assertEquals(listOf(listOf("server.kt"), listOf("README.md"), listOf("README.md")), read.map { it.changes?.files?.map { file -> file.path } })
    assertEquals(listOf("main", "main", "main"), read.map { it.branch })
    assertTrue(read.all { it.pointers.isEmpty() })
    assertEquals(listOf("backend · main · 1 file", "backend › libs/proto · main · 1 file", "web · main · 1 file"), repoHeads(read, repos).map { it.label })
  }

  @Test
  fun `a submodule at another commit than the recorded one is a pointer of its repository, with both commits`() = withTempHome { home ->
    val many = many(home)
    val repos = scanProject(many.toString(), environment).repos
    val proto = many.resolve("backend/libs/proto")
    val recorded = git(proto, "rev-parse", "HEAD")
    Files.writeString(proto.resolve("more.txt"), "more\n")
    git(proto, "add", "-A")
    git(proto, "commit", "-q", "-m", "more")
    val now = git(proto, "rev-parse", "HEAD")
    val read = readRepoChanges(repos, ChangesReader(), environment = environment)
    val backend = read.first { it.repo.name == "backend" }
    assertEquals(listOf(PointerMove("libs/proto", recorded, now)), backend.pointers)
    assertEquals(emptyList<String>(), backend.changes?.files?.map { it.path })
    // The submodule itself has nothing uncommitted.
    assertEquals(emptyList<String>(), read.first { it.repo.name == "backend/libs/proto" }.changes?.files?.map { it.path })
    assertEquals(listOf("libs/proto"), repoSelection(backend, emptySet()).paths)
    // Also for a submodule that the scan has as not initialised: its path is a pointer, and never a file that cannot be unticked.
    val unknown = readRepoChanges(repos.map { if (it.name == "backend/libs/proto") it.copy(initialised = false) else it }, ChangesReader(), environment = environment)
    assertEquals(listOf("libs/proto"), unknown.first { it.repo.name == "backend" }.pointers.map { it.path })
    assertEquals(emptyList<String>(), unknown.first { it.repo.name == "backend" }.changes?.files?.map { it.path })
  }

  @Test
  fun `no more than twelve repositories are read, a repository on no branch says its commit, and one that is not initialised is not read`() = withTempHome { home ->
    val many = many(home)
    val repos = scanProject(many.toString(), environment).repos
    git(many.resolve("web"), "checkout", "-q", "--detach")
    val read = readRepoChanges(repos, ChangesReader(), max = 2, environment = environment)
    assertEquals(listOf(false, false, true), read.map { it.notRead })
    assertNull(read[2].changes)
    val all = readRepoChanges(repos.map { if (it.name == "backend/libs/proto") it.copy(initialised = false) else it }, ChangesReader(), environment = environment)
    assertEquals(listOf("backend", "web"), all.map { it.repo.name })
    val web = all.first { it.repo.name == "web" }
    assertNull(web.branch)
    assertEquals(git(many.resolve("web"), "rev-parse", "--short=7", "HEAD"), web.head)
  }
}
