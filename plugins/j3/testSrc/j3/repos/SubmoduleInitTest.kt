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

class SubmoduleInitTest {
  private val id = "a".repeat(40)
  private val ok = SubmoduleState(SubmoduleStatus.OK, id)
  private val not = SubmoduleState(SubmoduleStatus.NOT_INITIALISED, id)
  private val tree = Repo("/w/a", "/p/s", "s", RepoKind.SELF)
  private fun sub(name: String, initialised: Boolean) = Repo("/w/a/$name", "/p/s", name, RepoKind.SUBMODULE, parent = "/w/a", initialised = initialised)

  @Test
  fun `the note is said only when a submodule is not initialised`() {
    assertEquals("submodules not initialised in this worktree", submoduleNote(listOf(ok, not)))
    assertNull(submoduleNote(listOf(ok, SubmoduleState(SubmoduleStatus.MOVED, id))))
    assertNull(submoduleNote(emptyList()))
  }

  @Test
  fun `the line of the thread tab offers Initialise for a worktree with a submodule that is not initialised`() {
    val line = submoduleLine(listOf(tree, sub("libs/proto", true), sub("libs/later", false)), worktree = true, state = InitState.Idle)
    assertEquals(SubmoduleLine("submodules not initialised in this worktree", button = "Initialise", tooltip = "Runs git submodule update --init in this worktree", running = false, problem = null), line)
    assertNull(submoduleLine(listOf(tree, sub("libs/proto", true)), worktree = true, state = InitState.Idle))
    assertNull(submoduleLine(null, worktree = true, state = InitState.Idle))
    // A thread in the project folder is not offered it: the line is about a worktree.
    assertNull(submoduleLine(listOf(tree, sub("libs/later", false)), worktree = false, state = InitState.Idle))
  }

  @Test
  fun `a submodule of a submodule that is not initialised offers nothing, because the command does not go that deep`() {
    val deep = Repo("/w/a/libs/proto/deep", "/p/s", "libs/proto/deep", RepoKind.SUBMODULE, parent = "/w/a/libs/proto", initialised = false)
    assertNull(submoduleLine(listOf(tree, sub("libs/proto", true), deep), worktree = true, state = InitState.Idle))
  }

  @Test
  fun `while it runs the line says so and has Stop, and a failure is said with the button again`() {
    val repos = listOf(tree, sub("libs/later", false))
    assertEquals(SubmoduleLine("Initialising submodules…", button = "Stop", tooltip = "Stop git submodule update", running = true, problem = null), submoduleLine(repos, true, InitState.Running))
    val failed = submoduleLine(repos, true, InitState.Failed("The submodules were not initialised. git said:\nfatal: transport 'file' not allowed"))
    assertEquals("Initialise", failed?.button)
    assertEquals("The submodules were not initialised. git said:\nfatal: transport 'file' not allowed", failed?.problem)
    // The failure of a run is not said any more once nothing is left to initialise.
    assertNull(submoduleLine(listOf(tree, sub("libs/later", true)), true, InitState.Failed("x")))
  }

  @Test
  fun `the command initialises, and neither forces, nor follows a remote branch, nor goes into submodules of submodules`() {
    assertEquals(listOf("git", "submodule", "update", "--init", "--"), INIT_COMMAND)
    for (word in listOf("--remote", "--force", "-f", "--recursive")) assertFalse(word in INIT_COMMAND, word)
  }

  @Test
  fun `a failure shows the last line of git through the filter for secrets`() {
    val said = initFailure("Cloning into 'x'...\nfatal: unable to access 'https://user:secret@example.invalid/x.git/': Authorization: Bearer abc", timedOut = false, stopped = false)
    assertTrue(said.startsWith("The submodules were not initialised. git said:\nCloning into 'x'...\nfatal: unable to access 'https://example.invalid/x.git/'"), said)
    assertFalse("secret" in said || "abc" in said, said)
    assertFalse("secret" in initFailure("fatal: could not read from https://user:secret@example.invalid/x.git", timedOut = false, stopped = false))
    assertEquals("Stopped. Some submodules may be initialised.", initFailure("anything", timedOut = false, stopped = true))
    assertEquals("git submodule update did not finish in 10 minutes and was stopped.", initFailure("", timedOut = true, stopped = false))
    assertEquals("The submodules were not initialised. git said nothing.", initFailure("\n", timedOut = false, stopped = false))
  }

  @Test
  fun `one run per thread at a time, and its end is its state`() {
    var runs = 0
    val inits = SubmoduleInits { _ -> runs++; if (runs == 1) "no" else null }
    assertEquals(InitState.Idle, inits.stateOf("t"))
    assertEquals("no", inits.start("t", "/w/a"))
    assertEquals(InitState.Failed("no"), inits.stateOf("t"))
    assertNull(inits.start("t", "/w/a"))
    assertEquals(InitState.Idle, inits.stateOf("t"))
    // A run that throws says no word of what went wrong inside.
    val broken = SubmoduleInits { error("https://user:secret@example.invalid") }
    assertEquals("git submodule update did not finish.", broken.start("t", "/w/a"))
  }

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

  @Test
  fun `the submodules of a new worktree are not initialised, and are after the command ran there`() = withTempHome { home ->
    val real = home.toRealPath()
    val proto = gitRepo(real.resolve("sources/proto"))
    val backend = gitRepo(real.resolve("backend"))
    git(backend, "submodule", "add", "-q", "--", proto.toString(), "libs/proto")
    git(backend, "commit", "-q", "-m", "a submodule")
    val tree = real.resolve("tree")
    git(backend, "worktree", "add", "-q", "-b", "j3/x", tree.toString())
    val before = worktreeReposOf(tree.toString(), backend.toString(), environment)
    assertEquals(listOf(true, false), before.map { it.initialised })
    assertEquals(listOf("backend", "libs/proto"), before.map { it.name })
    assertEquals(listOf(backend.toString(), backend.toString()), before.map { it.project })
    // git does not take a submodule from a folder unless it is told to: the failure is said, and nothing is initialised.
    val refused = initSubmodules(tree.toString(), environment)
    assertTrue(refused != null && refused.startsWith("The submodules were not initialised. git said:"), refused)
    assertEquals(listOf(true, false), worktreeReposOf(tree.toString(), backend.toString(), environment).map { it.initialised })
    val allowed = environment + mapOf("GIT_CONFIG_COUNT" to "1", "GIT_CONFIG_KEY_0" to "protocol.file.allow", "GIT_CONFIG_VALUE_0" to "always")
    assertNull(initSubmodules(tree.toString(), allowed))
    assertEquals(listOf(true, true), worktreeReposOf(tree.toString(), backend.toString(), environment).map { it.initialised })
    assertTrue(Files.exists(tree.resolve("libs/proto/README.md")))
    // Nothing of the checkout of the project was touched.
    assertEquals("", git(backend, "status", "--porcelain"))
  }
}
