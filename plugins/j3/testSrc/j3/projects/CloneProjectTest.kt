package j3.projects

import j3.worktrees.git
import j3.worktrees.gitRepo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

@OptIn(ExperimentalPathApi::class)
class CloneProjectTest {
  private fun <T> withTemp(block: (Path) -> T): T {
    val dir = Files.createTempDirectory("j3-clone").toRealPath()
    try { return block(dir) } finally { dir.deleteRecursively() }
  }

  private fun <T> blocking(block: suspend kotlinx.coroutines.CoroutineScope.() -> T): T = kotlinx.coroutines.runBlocking { withTimeout(60_000) { block() } }

  private fun ok(url: String, root: Path) = cloneTarget(url, root) as? CloneTarget.Ok ?: error("refused: ${cloneTarget(url, root)}")
  private fun refused(url: String, root: Path) = (cloneTarget(url, root) as? CloneTarget.Refused)?.reason ?: error("accepted: ${cloneTarget(url, root)}")

  @Test
  fun `the four forms of a repository address are accepted, each as it was typed`() = withTemp { root ->
    for (url in listOf(
      "https://example.com/acme/postplan.git", "https://example.com:8443/acme/postplan", "ssh://git@example.com/acme/postplan.git",
      "ssh://example.com:2222/acme/postplan.git", "git@example.com:acme/postplan.git", "deploy_1@host.example:postplan", "file:///srv/git/postplan.git",
    )) {
      val target = ok(url, root)
      assertEquals(url, target.url)
      assertEquals(root.resolve("postplan"), target.folder, url)
    }
    // Blanks around a pasted address are not part of it.
    assertEquals("https://example.com/acme/postplan.git", ok("  https://example.com/acme/postplan.git \n", root).url)
  }

  @Test
  fun `anything that is not one of the four forms is refused - options, other transports, paths, blanks, line breaks`() = withTemp { root ->
    for (url in listOf(
      "", "   ", "\n",
      "--upload-pack=touch /tmp/pwned", "-oProxyCommand=evil", "-u", "--", "--config=core.sshCommand=evil",
      "ext::sh -c 'touch /tmp/pwned'", "ext::ssh example.com", "fd::3", "https::https://example.com/x.git", "transport::address",
      "/srv/git/postplan.git", "./postplan", "../postplan", "~/postplan", "postplan", "C:\\repos\\postplan",
      "http://example.com/acme/postplan.git", "git://example.com/acme/postplan.git", "ftp://example.com/x.git", "HTTPS://example.com/acme/x.git",
      "https://example.com/acme/post plan.git", "https://example.com/acme/postplan.git\n--upload-pack=evil", "https://example.com/a\tb.git",
      "git@example.com:acme/postplan.git\nfoo", "https://example.com/acme/x.git\u0000",
      "https://", "https:///acme/x.git", "https://example.com", "https://example.com/", "ssh://", "ssh:///acme/x.git", "file://", "file:///", "file://relative/path",
      "-oProxyCommand=evil@example.com:acme/x.git", "git@-oProxyCommand=evil:acme/x.git", "git@example.com:", "git@example.com:-x", "@example.com:x", "git@:x",
      "ssh://-oProxyCommand=evil/acme/x.git", "ssh://git@-oProxyCommand=evil/x.git",
      "https://user:secret@example.com/acme/x.git", "https://token@example.com/acme/x.git",
    )) {
      val reason = refused(url, root)
      assertTrue(reason.isNotBlank(), url)
    }
    assertEquals("Type the address of a repository.", refused(" ", root))
    assertEquals("j3 does not take a user name or a password in an address. Sign in with git's own credential helper, or use an SSH address.", refused("https://user:secret@example.com/acme/x.git", root))
  }

  @Test
  fun `the folder is named after the last part of the address, made safe, and numbered when taken`() = withTemp { root ->
    assertEquals(root.resolve("postplan"), ok("https://example.com/acme/postplan.git/", root).folder)
    assertEquals(root.resolve("post-plan"), ok("https://example.com/acme/post%20plan.git", root).folder)
    assertEquals(root.resolve("postplan"), ok("git@example.com:postplan.git", root).folder)
    // Nothing of the address can name a folder outside the root, or a hidden one.
    for (url in listOf("https://example.com/acme/..", "https://example.com/acme/.git", "file:///srv/..", "git@example.com:..", "https://example.com/x/.hidden.git", "https://example.com/x/-rf")) {
      val folder = ok(url, root).folder
      assertEquals(root, folder.parent, url)
      assertFalse(folder.fileName.toString().startsWith(".") || folder.fileName.toString().startsWith("-"), "$url -> $folder")
    }
    assertEquals(root.resolve("project"), ok("https://example.com/acme/..", root).folder)
    Files.createDirectories(root.resolve("postplan"))
    assertEquals(root.resolve("postplan-2"), ok("https://example.com/acme/postplan.git", root).folder)
    // A file of that name takes the name as well.
    Files.writeString(root.resolve("postplan-2"), "")
    assertEquals(root.resolve("postplan-3"), ok("https://example.com/acme/postplan.git", root).folder)
  }

  @Test
  fun `the command disables hooks and submodules and passes the address after the end of options`() = withTemp { root ->
    val target = ok("https://example.com/acme/postplan.git", root)
    assertEquals(
      listOf("-c", "core.hooksPath=/dev/null", "clone", "--no-recurse-submodules", "--", "https://example.com/acme/postplan.git", root.resolve("postplan").toString()),
      cloneCommand(target),
    )
    assertFalse(cloneCommand(target).any { it.contains("protocol.ext") })
  }

  /** A local repository, and a template whose hook would leave a marker in whatever is cloned with it. */
  private fun source(dir: Path): Triple<Path, Path, Path> {
    val source = gitRepo(dir.resolve("source"))
    val template = dir.resolve("template")
    val marker = dir.resolve("hook-ran")
    Files.createDirectories(template.resolve("hooks"))
    val hook = template.resolve("hooks/post-checkout")
    Files.writeString(hook, "#!/bin/sh\ntouch '$marker'\n")
    hook.toFile().setExecutable(true)
    return Triple(source, template, marker)
  }

  @Test
  fun `a local repository is cloned through a file address, and no hook runs`() = withTemp { dir ->
    val (source, template, marker) = source(dir)
    // The hook does run for a clone that leaves hooks on: the fixture is a real one.
    git(dir, "clone", "-q", "--template=$template", "--", "file://$source", dir.resolve("control").toString())
    assertTrue(Files.exists(marker), "the fixture's hook must run when hooks are on")
    Files.delete(marker)

    val root = dir.resolve("projects")
    val target = ok("file://$source", root)
    val outcome = blocking { cloneProject(target, environment = mapOf("GIT_TEMPLATE_DIR" to template.toString())) }
    assertEquals(CloneOutcome.Done(root.resolve("source")), outcome)
    assertEquals("hello\n", Files.readString(root.resolve("source/README.md")))
    assertFalse(Files.exists(marker), "a hook ran during the clone")
  }

  @Test
  fun `a clone that fails says why in git's words and leaves no folder behind`() = withTemp { dir ->
    val root = dir.resolve("projects")
    val target = ok("file://${dir.resolve("no-such-repository")}", root)
    val outcome = blocking { cloneProject(target) } as CloneOutcome.Failed
    assertTrue(outcome.reason.contains("no-such-repository"), outcome.reason)
    assertFalse(Files.exists(target.folder))
    // The root was made for this clone and holds nothing: it goes too.
    assertFalse(Files.exists(root))
  }

  @Test
  fun `a folder that somebody else made meanwhile is not cloned into and not removed`() = withTemp { dir ->
    val (source, _, _) = source(dir)
    val root = dir.resolve("projects")
    val target = ok("file://$source", root)
    Files.createDirectories(target.folder)
    Files.writeString(target.folder.resolve("mine.txt"), "keep")
    val outcome = blocking { cloneProject(target) }
    assertTrue(outcome is CloneOutcome.Failed, outcome.toString())
    assertEquals("keep", Files.readString(target.folder.resolve("mine.txt")))
  }

  @Test
  fun `a cancelled clone stops git and removes the folder it had begun`() = withTemp { dir ->
    val root = dir.resolve("projects")
    Files.createDirectories(root)
    val target = CloneTarget.Ok("file:///unused", root.resolve("slow"))
    blocking {
      // Stands in for a git that takes its time: it makes the folder's first file and then hangs.
      val running = async(Dispatchers.Default) { cloneProject(target, command = listOf("/bin/sh", "-c", "echo partial > '${target.folder}/partial'; sleep 30")) }
      withTimeout(10_000) { while (!Files.exists(target.folder.resolve("partial"))) delay(20) }
      val started = System.currentTimeMillis()
      withTimeout(10_000) { running.cancelAndJoin() }
      assertTrue(running.isCancelled)
      assertTrue(System.currentTimeMillis() - started < 8_000)
      assertFalse(Files.exists(target.folder))
      // The root was there before: it stays.
      assertTrue(Files.isDirectory(root))
    }
  }

  @Test
  fun `a clone that takes longer than its limit is stopped, reported, and leaves no folder`() = withTemp { dir ->
    val root = dir.resolve("projects")
    val target = CloneTarget.Ok("file:///unused", root.resolve("slow"))
    val outcome = blocking { cloneProject(target, command = listOf("/bin/sh", "-c", "sleep 30"), timeoutSeconds = 1) }
    assertTrue(outcome is CloneOutcome.Failed, outcome.toString())
    assertFalse(Files.exists(target.folder))
  }

  @Test
  fun `the reason of a failed clone is git's first fatal line, not the advice after it`() {
    assertEquals("repository 'https://example.com/x.git/' not found", cloneFailure("Cloning into 'x'...\nfatal: repository 'https://example.com/x.git/' not found\n"))
    assertEquals("'x' does not appear to be a git repository", cloneFailure("fatal: 'x' does not appear to be a git repository\nfatal: Could not read from remote repository.\n\nPlease make sure you have the correct access rights\nand the repository exists."))
    assertEquals(null, cloneFailure("warning: something\n"))
  }

  @Test
  fun `the line at the foot of the list says what is going on`() {
    assertEquals("Cloning postplan…" to "Cancel", CloneNotice("postplan").let { it.text to it.button })
    assertEquals("postplan was not cloned: repository not found" to "Dismiss", CloneNotice("postplan", "repository not found").let { it.text to it.button })
  }
}
