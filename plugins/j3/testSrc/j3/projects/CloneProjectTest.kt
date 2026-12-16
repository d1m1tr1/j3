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
      listOf(
        "-c", "core.hooksPath=/dev/null", "-c", "protocol.ext.allow=never", "-c", "protocol.fd.allow=never", "-c", "core.fsmonitor=false", "-c", "submodule.recurse=false",
        "clone", "--template=", "--no-checkout", "--no-recurse-submodules", "--progress", "--", "https://example.com/acme/postplan.git", root.resolve("postplan").toString(),
      ),
      cloneCommand(target),
    )
    // Submodules are never asked for, and only the transports of the accepted forms are let through.
    assertFalse(cloneCommand(target).any { it == "--recurse-submodules" })
    assertEquals("https:ssh:file", CLONE_ENVIRONMENT["GIT_ALLOW_PROTOCOL"])
    assertEquals("0", CLONE_ENVIRONMENT["GIT_TERMINAL_PROMPT"])
    // The configuration of the user and of the machine is not read, and no template folder is taken from outside.
    assertEquals("/dev/null", CLONE_ENVIRONMENT["GIT_CONFIG_GLOBAL"])
    assertEquals("/dev/null", CLONE_ENVIRONMENT["GIT_CONFIG_SYSTEM"])
    assertEquals("1", CLONE_ENVIRONMENT["GIT_CONFIG_NOSYSTEM"])
    // Nor a configuration, a git folder or git's own programs through the environment.
    for (name in listOf("GIT_TEMPLATE_DIR", "GIT_CONFIG_COUNT", "GIT_CONFIG_PARAMETERS", "GIT_CONFIG", "GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE", "GIT_EXEC_PATH", "GIT_PROXY_COMMAND")) {
      assertTrue(name in CLONE_UNSET, name)
    }
    // The one thing taken from the user's configuration: the credential helpers, each passed by itself after the list is emptied.
    val withHelpers = cloneCommand(target, listOf("osxkeychain", "!gh auth git-credential"))
    val at = withHelpers.indexOf("clone")
    assertEquals(listOf("-c", "credential.helper=", "-c", "credential.helper=osxkeychain", "-c", "credential.helper=!gh auth git-credential"), withHelpers.subList(at - 6, at))
  }

  @Test
  fun `the credential helpers are read from the user's configuration, and nothing else is`() = withTemp { dir ->
    val config = dir.resolve("gitconfig")
    Files.writeString(config, "[credential]\n\thelper = osxkeychain\n\thelper = \"!gh auth git-credential\"\n[url \"file:///elsewhere\"]\n\tinsteadOf = file:///typed\n")
    assertEquals(listOf("osxkeychain", "!gh auth git-credential"), credentialHelpers(dir.toString(), mapOf("GIT_CONFIG_GLOBAL" to config.toString())))
    Files.writeString(config, "[core]\n\teditor = vi\n")
    assertEquals(emptyList<String>(), credentialHelpers(dir.toString(), mapOf("GIT_CONFIG_GLOBAL" to config.toString())))
    // An empty value takes back the helpers before it: only what comes after it is the user's choice.
    Files.writeString(config, "[credential]\n\thelper = old-helper\n\thelper =\n\thelper = current-helper\n")
    assertEquals(listOf("current-helper"), credentialHelpers(dir.toString(), mapOf("GIT_CONFIG_GLOBAL" to config.toString())))
    assertEquals(listOf("b", "c d"), helpersOf("a\u0000\u0000b\u0000c d\u0000"))
    assertEquals(emptyList<String>(), helpersOf("a\u0000\u0000"))
    assertEquals(emptyList<String>(), helpersOf(""))
  }

  @Test
  fun `the user's configuration cannot run a program or send the clone to another address`() = withTemp { dir ->
    val (source, template, marker) = source(dir)
    // Another repository, which the user's configuration would send every clone of the source to.
    val other = gitRepo(dir.resolve("other"))
    Files.writeString(other.resolve("README.md"), "the other repository\n")
    git(other, "add", "-A")
    git(other, "commit", "-q", "-m", "other")
    val config = dir.resolve("gitconfig")
    Files.writeString(config, "[init]\n\ttemplateDir = $template\n[url \"file://$other\"]\n\tinsteadOf = file://$source\n")
    val environment = mapOf("GIT_CONFIG_GLOBAL" to config.toString(), "GIT_TEMPLATE_DIR" to template.toString())
    // The fixture is a real one: an ordinary clone with that configuration goes to the other repository and runs the hook.
    val control = ProcessBuilder("git", "clone", "-q", "--", "file://$source", dir.resolve("control").toString()).redirectErrorStream(true)
    control.environment()["GIT_CONFIG_GLOBAL"] = config.toString()
    assertEquals(0, control.start().also { it.inputStream.readAllBytes() }.waitFor())
    assertEquals("the other repository\n", Files.readString(dir.resolve("control/README.md")))
    assertTrue(Files.exists(marker), "the fixture's hook must run in an ordinary clone")
    Files.delete(marker)

    val target = ok("file://$source", dir.resolve("projects"))
    // A configuration given through the environment is no way round either.
    val injected = environment + mapOf("GIT_CONFIG_COUNT" to "1", "GIT_CONFIG_KEY_0" to "url.file://$other.insteadOf", "GIT_CONFIG_VALUE_0" to "file://$source")
    assertEquals(CloneOutcome.Done(target.folder), blocking { cloneProject(target, environment = injected) })
    assertEquals("hello\n", Files.readString(target.folder.resolve("README.md")))
    assertFalse(Files.exists(marker), "a hook ran during the clone")
    assertFalse(Files.exists(target.folder.resolve(".git/hooks/post-checkout")), "a hook of the user's template was copied into the clone")
    assertEquals("file://$source", git(target.folder, "remote", "get-url", "origin").let { it })
  }

  @Test
  fun `the helpers of a clone come from the user's own configuration, never from what the caller passes`() = withTemp { dir ->
    val source = gitRepo(dir.resolve("source"))
    val config = dir.resolve("gitconfig")
    Files.writeString(config, "[credential]\n\thelper = from-the-caller\n")
    val asked = ArrayList<String>()
    val target = ok("file://$source", dir.resolve("projects"))
    val outcome = blocking { cloneProject(target, environment = mapOf("GIT_CONFIG_GLOBAL" to config.toString()), helpers = { where -> asked += where; emptyList() }) }
    assertEquals(CloneOutcome.Done(target.folder), outcome)
    // Asked once, for the clone's own folder, and not handed the caller's environment.
    assertEquals(listOf(target.folder.parent.toString()), asked)
  }

  @Test
  fun `when the filters of the clone cannot be listed nothing is checked out and the folder goes`() = withTemp { dir ->
    val source = gitRepo(dir.resolve("source"))
    val target = ok("file://$source", dir.resolve("projects"))
    val outcome = blocking { cloneProject(target, listConfig = listOf("git", "config", "--no-such-option")) }
    assertTrue(outcome is CloneOutcome.Failed, outcome.toString())
    assertTrue((outcome as CloneOutcome.Failed).reason.startsWith("The clone's filters could not be listed"), outcome.reason)
    assertFalse(Files.exists(target.folder))
  }

  @Test
  fun `the files are checked out with every filter of the user's configuration switched off`() {
    assertEquals(setOf("lfs", "my.odd name"), filterNames("filter.lfs.smudge\nfilter.lfs.process\nfilter.lfs.required\nfilter.my.odd name.clean\ncore.editor\nfilter.broken\n\n"))
    assertEquals(emptySet<String>(), filterNames(""))
    val command = checkoutCommand(setOf("lfs"))
    assertEquals(listOf("-c", "core.hooksPath=/dev/null", "-c", "core.fsmonitor=false"), command.take(4))
    for (setting in listOf("filter.lfs.smudge=", "filter.lfs.process=", "filter.lfs.clean=", "filter.lfs.required=false")) {
      val at = command.indexOf(setting)
      assertTrue(at > 0 && command[at - 1] == "-c", "$setting in $command")
    }
    assertEquals(listOf("reset", "--hard", "--quiet"), command.takeLast(3))
  }

  @Test
  fun `a filter of the user's own configuration that the repository asks for does not run during the clone`() = withTemp { dir ->
    val source = gitRepo(dir.resolve("source"))
    Files.writeString(source.resolve(".gitattributes"), "*.txt filter=evil\n")
    Files.writeString(source.resolve("data.txt"), "payload\n")
    git(source, "add", "-A")
    git(source, "commit", "-q", "-m", "attributes")
    val marker = dir.resolve("filter-ran")
    // What a user may have in their own git configuration: a filter that runs a command on every file it is named for.
    val config = dir.resolve("gitconfig")
    Files.writeString(config, "[filter \"evil\"]\n\tsmudge = \"sh -c 'touch $marker; cat'\"\n\trequired = true\n")
    val environment = mapOf("GIT_CONFIG_GLOBAL" to config.toString())
    // The fixture is a real one: an ordinary clone with that configuration runs the filter.
    val control = ProcessBuilder("git", "clone", "-q", "--", "file://$source", dir.resolve("control").toString()).redirectErrorStream(true)
    control.environment().putAll(environment)
    assertEquals(0, control.start().also { it.inputStream.readAllBytes() }.waitFor())
    assertTrue(Files.exists(marker), "the fixture's filter must run in an ordinary clone")
    Files.delete(marker)

    val target = ok("file://$source", dir.resolve("projects"))
    assertEquals(CloneOutcome.Done(target.folder), blocking { cloneProject(target, environment = environment) })
    assertFalse(Files.exists(marker), "a filter ran during the clone")
    // The files are there, as they are stored.
    assertEquals("payload\n", Files.readString(target.folder.resolve("data.txt")))
    assertEquals("hello\n", Files.readString(target.folder.resolve("README.md")))
  }

  @Test
  fun `a repository without a commit is cloned as it is`() = withTemp { dir ->
    val source = dir.resolve("empty")
    Files.createDirectories(source)
    git(source, "init", "-q", "-b", "main")
    val target = ok("file://$source", dir.resolve("projects"))
    assertEquals(CloneOutcome.Done(target.folder), blocking { cloneProject(target) })
    assertTrue(Files.isDirectory(target.folder.resolve(".git")))
  }

  @Test
  fun `a folder that took the place of the one j3 made is not removed`() = withTemp { dir ->
    val root = dir.resolve("projects")
    Files.createDirectories(root)
    val target = CloneTarget.Ok("file:///unused", root.resolve("swapped"))
    // Stands in for a git that fails after somebody moved j3's folder away and put their own there.
    val swap = "mv '${target.folder}' '${root.resolve("moved")}'; mkdir '${target.folder}'; echo theirs > '${target.folder}/theirs.txt'; exit 1"
    val outcome = blocking { cloneProject(target, command = listOf("/bin/sh", "-c", swap)) }
    assertTrue(outcome is CloneOutcome.Failed, outcome.toString())
    assertEquals("theirs\n", Files.readString(target.folder.resolve("theirs.txt")))
  }

  @Test
  fun `a root that was there before the clone, even empty, stays when the clone fails`() = withTemp { dir ->
    val root = dir.resolve("projects")
    Files.createDirectories(root)
    val target = ok("file://${dir.resolve("no-such-repository")}", root)
    assertTrue(blocking { cloneProject(target) } is CloneOutcome.Failed)
    assertTrue(Files.isDirectory(root))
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

  // --- one clone at a time, with its line ------------------------------------------------------------------------------

  private val target = CloneTarget.Ok("https://example.com/acme/postplan.git", Path.of("/projects/postplan"))

  private suspend fun ProjectCloner.awaitNotice(wanted: (CloneNotice?) -> Boolean) = withTimeout(10_000) { while (!wanted(notice.value)) delay(5) }

  @Test
  fun `a clone shows its line while it runs, registers the folder when it is done, and then the line goes`() = blocking {
    val background = kotlinx.coroutines.CoroutineScope(Dispatchers.Default + kotlinx.coroutines.SupervisorJob())
    try {
      val cloner = ProjectCloner(background)
      val go = kotlinx.coroutines.CompletableDeferred<Unit>()
      val registered = java.util.concurrent.CopyOnWriteArrayList<Path>()
      assertTrue(cloner.start(target, clone = { go.await(); CloneOutcome.Done(target.folder) }, onDone = { registered.add(it) }))
      assertEquals(CloneNotice("postplan"), cloner.notice.value)
      // One at a time.
      assertFalse(cloner.start(target, clone = { error("must not run") }, onDone = {}))
      go.complete(Unit)
      cloner.awaitNotice { it == null }
      assertEquals(listOf(target.folder), registered.toList())
    }
    finally {
      background.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
    }
  }

  @Test
  fun `a clone that fails, or whose folder cannot be made a project, leaves a line that says why until it is dismissed`() = blocking {
    val background = kotlinx.coroutines.CoroutineScope(Dispatchers.Default + kotlinx.coroutines.SupervisorJob())
    try {
      val cloner = ProjectCloner(background)
      cloner.start(target, clone = { CloneOutcome.Failed("repository not found") }, onDone = {})
      cloner.awaitNotice { it?.problem != null }
      assertEquals(CloneNotice("postplan", "repository not found"), cloner.notice.value)
      cloner.cancel()
      assertEquals(null, cloner.notice.value)
      // Something breaks while the clone runs or after it: not "Cloning…" for ever.
      cloner.start(target, clone = { throw java.io.IOException("disk full") }, onDone = {})
      cloner.awaitNotice { it?.problem != null }
      assertEquals("disk full", cloner.notice.value!!.problem)
      cloner.cancel()
      cloner.start(target, clone = { CloneOutcome.Done(target.folder) }, onDone = { throw java.io.IOException("projects.json cannot be written") })
      cloner.awaitNotice { it?.problem != null }
      assertTrue(cloner.notice.value!!.problem!!.contains("projects.json cannot be written"), cloner.notice.value.toString())
    }
    finally {
      background.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
    }
  }

  @Test
  fun `a cancelled clone keeps its place until it has cleaned up, and never takes away the line of the next one`() = blocking {
    val background = kotlinx.coroutines.CoroutineScope(Dispatchers.Default + kotlinx.coroutines.SupervisorJob())
    try {
      repeat(20) { round ->
        val cloner = ProjectCloner(background)
        val cleaned = kotlinx.coroutines.CompletableDeferred<Unit>()
        val cleaning = kotlinx.coroutines.CompletableDeferred<Unit>()
        cloner.start(target, onDone = {}, clone = {
          try { kotlinx.coroutines.awaitCancellation() }
          finally { kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { cleaning.complete(Unit); cleaned.await() } }
        })
        cloner.cancel()
        withTimeout(10_000) { cleaning.await() }
        // Still removing its folder: a second clone into the same place must wait.
        val second = CloneTarget.Ok(target.url, Path.of("/projects/second"))
        assertFalse(cloner.start(second, clone = { CloneOutcome.Done(second.folder) }, onDone = {}), "round $round")
        cleaned.complete(Unit)
        withTimeout(10_000) { while (!cloner.start(second, clone = { kotlinx.coroutines.awaitCancellation() }, onDone = {})) delay(2) }
        delay(20)
        assertEquals(CloneNotice("second"), cloner.notice.value, "round $round")
        cloner.cancel()
        cloner.awaitNotice { it == null }
      }
    }
    finally {
      background.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
    }
  }

  @Test
  fun `a cancel that comes when the clone is done is too late - the folder becomes a project`() = blocking {
    val background = kotlinx.coroutines.CoroutineScope(Dispatchers.Default + kotlinx.coroutines.SupervisorJob())
    try {
      val cloner = ProjectCloner(background)
      val registering = kotlinx.coroutines.CompletableDeferred<Unit>()
      val go = kotlinx.coroutines.CompletableDeferred<Unit>()
      val registered = java.util.concurrent.CopyOnWriteArrayList<Path>()
      cloner.start(target, clone = { CloneOutcome.Done(target.folder) }, onDone = { registering.complete(Unit); go.await(); registered.add(it) })
      withTimeout(10_000) { registering.await() }
      cloner.cancel()
      go.complete(Unit)
      cloner.awaitNotice { it == null }
      withTimeout(10_000) { while (registered.isEmpty()) delay(5) }
      assertEquals(listOf(target.folder), registered.toList())
    }
    finally {
      background.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
    }
  }

  @Test
  fun `the line at the foot of the list says what is going on`() {
    assertEquals("Cloning postplan…" to "Cancel", CloneNotice("postplan").let { it.text to it.button })
    assertEquals("Could not clone postplan: repository not found" to "Dismiss", CloneNotice("postplan", "repository not found").let { it.text to it.button })
  }

  @Test
  fun `the line at the foot of the list shows no credentials and no token of what git said`() = blocking {
    val background = kotlinx.coroutines.CoroutineScope(Dispatchers.Default + kotlinx.coroutines.SupervisorJob())
    try {
      val cloner = ProjectCloner(background)
      cloner.start(target, clone = { CloneOutcome.Failed("unable to access 'https://bob:hunter2@example.com/x.git/': 403") }, onDone = {})
      cloner.awaitNotice { it?.problem != null }
      assertFalse(cloner.notice.value!!.text.contains("hunter2"), cloner.notice.value!!.text)
      cloner.cancel()
      cloner.awaitNotice { it == null }
      cloner.start(target, clone = { throw IllegalStateException("token ghp_abcdefghijklmnopqrstuvwxyz0123456789AB refused") }, onDone = {})
      cloner.awaitNotice { it?.problem != null }
      assertFalse(cloner.notice.value!!.text.contains("ghp_"), cloner.notice.value!!.text)
    }
    finally {
      background.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
    }
  }
}
