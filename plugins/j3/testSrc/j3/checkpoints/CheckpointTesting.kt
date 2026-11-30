package j3.checkpoints

import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import java.nio.file.Files
import java.nio.file.Path

/** The checkout that lies around the folders tests work in, if there is one: under Bazel the platform checkout. */
internal fun enclosingCheckout(): Path? {
  val starts = listOfNotNull(System.getProperty("java.io.tmpdir"), System.getProperty("user.dir"), System.getenv("TEST_TMPDIR"))
  for (start in starts) {
    var folder: Path? = try { Path.of(start).toRealPath() } catch (_: Exception) { null }
    while (folder != null) {
      if (Files.isDirectory(folder.resolve(".git").resolve("objects"))) return folder
      folder = folder.parent
    }
  }
  return null
}

/** The repository of the checkout around the tests: its `.git`, by its real path. Null when there is none. */
internal fun enclosingRepository(): Path? = enclosingCheckout()?.resolve(".git")?.let { real(it) }

private fun real(path: Path): Path = try { path.toRealPath() } catch (_: Exception) { path.toAbsolutePath().normalize() }

/** Whether [folder] is a repository itself, as git tells one: `HEAD`, `objects` and `refs` in it. */
private fun isRepository(folder: Path): Boolean =
  Files.isRegularFile(folder.resolve("HEAD")) && Files.isDirectory(folder.resolve("objects")) && Files.isDirectory(folder.resolve("refs"))

/** The repository that holds the objects of the git folder [gitDir]: for a worktree's own folder, the one its `commondir` names. */
private fun commonOf(gitDir: Path): Path {
  val named = try { Files.readString(gitDir.resolve("commondir")).trim() } catch (_: Exception) { return real(gitDir) }
  return real(gitDir.resolve(named))
}

/**
 * The repository a git [command] started in [dir] with [environment] works in, found as git finds it: the one the
 * environment or the command names, else the first one from [dir] upwards, not past a folder of
 * `GIT_CEILING_DIRECTORIES`. Null when there is none. Reads only, and starts nothing.
 */
internal fun repositoryOf(dir: Path, command: List<String>, environment: Map<String, String>): Path? {
  var from = dir
  var named: String? = environment["GIT_DIR"]
  val args = command.drop(1)
  var at = 0
  // The options before the command's own name.
  while (at < args.size && args[at].startsWith("-")) {
    val arg = args[at]
    when {
      arg.startsWith("--git-dir=") -> named = arg.removePrefix("--git-dir=")
      arg == "--git-dir" && at + 1 < args.size -> named = args[++at]
      arg == "-C" && at + 1 < args.size -> from = from.resolve(args[++at])
      arg == "-c" || arg == "--work-tree" || arg == "--namespace" || arg == "--exec-path" -> at++
    }
    at++
  }
  environment["GIT_COMMON_DIR"]?.let { return real(from.resolve(it)) }
  if (named != null) return commonOf(from.resolve(named))
  val ceilings = environment["GIT_CEILING_DIRECTORIES"].orEmpty().split(java.io.File.pathSeparatorChar).filter { it.isNotEmpty() }.map { real(Path.of(it)) }.toSet()
  var folder: Path? = real(from)
  while (folder != null) {
    val dotGit = folder.resolve(".git")
    if (Files.isDirectory(dotGit)) return commonOf(dotGit)
    if (Files.isRegularFile(dotGit)) {
      val line = try { Files.readString(dotGit).trim() } catch (_: Exception) { "" }
      if (line.startsWith("gitdir:")) return commonOf(folder.resolve(line.removePrefix("gitdir:").trim()))
    }
    if (isRepository(folder)) return commonOf(folder)
    val parent = folder.parent
    if (parent != null && parent in ceilings) return null
    folder = parent
  }
  return null
}

/** Whether [command] starts git, by the name of its program. */
internal fun startsGit(command: List<String>): Boolean = command.firstOrNull()?.substringAfterLast('/')?.removeSuffix(".exe") == "git"

/**
 * Whether a git [command] only asks whose folder it is in: `rev-parse`, and `config` that lists. j3 has to ask that
 * of a folder before it knows the answer, and the answer may be "the repository around". Such a command writes nothing.
 */
internal fun asksOnly(command: List<String>): Boolean {
  val args = command.drop(1)
  var at = 0
  while (at < args.size && args[at].startsWith("-")) at += if (args[at] in setOf("-c", "-C", "--git-dir", "--work-tree", "--namespace", "--exec-path")) 2 else 1
  val own = args.drop(at)
  return when (own.firstOrNull()) {
    "rev-parse" -> true
    "config" -> "--list" in own && own.none { it in WRITES_CONFIG }
    else -> false
  }
}

private val WRITES_CONFIG = setOf("--add", "--unset", "--unset-all", "--replace-all", "--rename-section", "--remove-section", "--edit", "-e", "set", "unset", "edit")

/**
 * Runs [block] and fails when a git command that j3 started in it worked in the repository [around], or was given
 * its objects to write to. A command that only asks whose folder it is in ([asksOnly]) may get that repository for
 * an answer. Only what [block] starts counts: what anyone else writes there meanwhile is not looked at.
 */
internal fun <T> startingNoGitIn(around: Path?, block: () -> T): T {
  if (around == null) return block()
  val strayed = java.util.Collections.synchronizedList(ArrayList<String>())
  val before = j3.git.processStarting
  j3.git.processStarting = { dir, command, environment ->
    before?.invoke(dir, command, environment)
    if (startsGit(command)) {
      val objects = environment["GIT_OBJECT_DIRECTORY"]?.let { real(Path.of(dir).resolve(it)) }
      if (objects == around.resolve("objects") || !asksOnly(command) && repositoryOf(Path.of(dir), command, environment) == around) {
        strayed += "git ${command.drop(1).joinToString(" ")} in $dir"
      }
    }
  }
  try {
    return block()
  }
  finally {
    j3.git.processStarting = before
    assertEquals(emptyList<String>(), strayed.toList(), "a test started git in the checkout around it: $around")
  }
}

/**
 * A test of snapshots: [block] runs with a temporary j3 home, and no git command it starts may work in the checkout
 * around the tests. A snapshot that went to another repository than its own shows here. What another checkout of the
 * same repository commits while the test runs does not.
 */
internal fun <T> checkpointTest(block: (Path) -> T): T = startingNoGitIn(enclosingRepository()) { withTempHome(block) }

/** What `git cat-file blob` gives for [spec], byte for byte. The command names its repository. */
internal fun blob(repo: Path, spec: String): ByteArray {
  val process = ProcessBuilder("git", "--git-dir=${repo.resolve(".git")}", "--work-tree=$repo", "cat-file", "blob", spec)
    .directory(repo.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD).start()
  val bytes = process.inputStream.readAllBytes()
  check(process.waitFor() == 0) { "git cat-file blob $spec failed" }
  return bytes
}
