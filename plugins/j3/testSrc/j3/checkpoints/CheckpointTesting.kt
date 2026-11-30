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

/** Whether [folder] is a repository itself, as git tells one: `HEAD` in it, and its objects and refs in it or in the repository its `commondir` names. */
private fun isRepository(folder: Path): Boolean {
  if (!Files.isRegularFile(folder.resolve("HEAD"))) return false
  val common = commonOf(folder)
  return Files.isDirectory(common.resolve("objects")) && Files.isDirectory(common.resolve("refs"))
}

/** The repository that holds the objects of the git folder [gitDir]: for a worktree's own folder, the one its `commondir` names. */
private fun commonOf(gitDir: Path): Path {
  val named = try { Files.readString(gitDir.resolve("commondir")).trim() } catch (_: Exception) { return real(gitDir) }
  return real(gitDir.resolve(named))
}

/** The git folder that [path] names: itself, or for a file that says `gitdir: <folder>`, as a second checkout has, that folder. */
private fun gitDirAt(path: Path): Path {
  if (!Files.isRegularFile(path)) return path
  val line = try { Files.readString(path).trim() } catch (_: Exception) { return path }
  return if (line.startsWith("gitdir:")) path.resolveSibling(line.removePrefix("gitdir:").trim()).normalize() else path
}

/** The options of git that take their value as the next word. */
private val TAKES_VALUE = setOf("-c", "-C", "--git-dir", "--work-tree", "--namespace", "--exec-path", "--super-prefix", "--config-env", "--attr-source")

/** What a git [command] says before its own name: the folder it runs in after every `-C`, and the repository and the files it names. */
internal class GitStart(val from: Path, val gitDir: String?, val workTree: String?, val own: List<String>)

internal fun gitStart(dir: Path, command: List<String>): GitStart {
  var from = dir
  var gitDir: String? = null
  var workTree: String? = null
  val args = command.drop(1)
  var at = 0
  while (at < args.size && args[at].startsWith("-")) {
    val arg = args[at]
    when {
      arg.startsWith("--git-dir=") -> gitDir = arg.removePrefix("--git-dir=")
      arg.startsWith("--work-tree=") -> workTree = arg.removePrefix("--work-tree=")
      arg == "--git-dir" && at + 1 < args.size -> gitDir = args[at + 1]
      arg == "--work-tree" && at + 1 < args.size -> workTree = args[at + 1]
      arg == "-C" && at + 1 < args.size -> from = from.resolve(args[at + 1])
    }
    at += if (arg in TAKES_VALUE) 2 else 1
  }
  return GitStart(from, gitDir, workTree, args.drop(minOf(at, args.size)))
}

/**
 * The repository a git [command] started in [dir] with [environment] works in, found as git finds it: the one the
 * command or the environment names, else the first one from [dir] upwards, not past a folder of
 * `GIT_CEILING_DIRECTORIES`. A folder named `.git` that is no repository is passed by, as git passes it by. Null
 * when there is none. Reads only, and starts nothing.
 */
internal fun repositoryOf(dir: Path, command: List<String>, environment: Map<String, String>): Path? {
  val start = gitStart(dir, command)
  val from = start.from
  environment["GIT_COMMON_DIR"]?.let { return real(from.resolve(it)) }
  (start.gitDir ?: environment["GIT_DIR"])?.let { return commonOf(gitDirAt(from.resolve(it))) }
  val ceilings = environment["GIT_CEILING_DIRECTORIES"].orEmpty().split(java.io.File.pathSeparatorChar).filter { it.isNotEmpty() }.map { real(Path.of(it)) }.toSet()
  var folder: Path? = real(from)
  while (folder != null) {
    val dotGit = folder.resolve(".git")
    if (Files.isDirectory(dotGit) && isRepository(dotGit)) return commonOf(dotGit)
    if (Files.isRegularFile(dotGit)) gitDirAt(dotGit).takeIf { it != dotGit && isRepository(it) }?.let { return commonOf(it) }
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
 * Whether a git [command] only asks whose folder it is in: `rev-parse`, and `config` that lists and names no
 * setting. j3 has to ask that of a folder before it knows the answer, and the answer may be "the repository
 * around". Such a command writes nothing.
 */
internal fun asksOnly(command: List<String>): Boolean {
  val own = gitStart(Path.of("."), command).own
  return when (own.firstOrNull()) {
    "rev-parse" -> true
    // Every word an option, one of them the listing: a word that is no option names a setting, and a second one is its new value.
    "config" -> {
      // Without the files an option names: `--file .git/config` reads that file.
      val words = ArrayList<String>()
      var at = 1
      while (at < own.size) {
        if (own[at] in CONFIG_TAKES_VALUE) {
          if (at + 1 >= own.size) return false
          at += 2
          continue
        }
        words += own[at++]
      }
      words.all { it.startsWith("-") && it != "--" } && words.any { it == "--list" || it == "-l" } && words.none { it in WRITES_CONFIG }
    }
    else -> false
  }
}

private val CONFIG_TAKES_VALUE = setOf("--file", "-f", "--blob", "--type", "--default")
private val WRITES_CONFIG = setOf("--add", "--unset", "--unset-all", "--replace-all", "--rename-section", "--remove-section", "--edit", "-e")

/**
 * Whether a git [command] started in [dir] with [environment] strays into the repository [around], or into the
 * checkout that repository is of: it works in that repository, unless it only asks whose folder it is in
 * ([asksOnly]); or it is given objects, an index or a shared repository folder inside it or anywhere in its
 * checkout, or files whose nearest repository it is, whatever repository the command names. Inside the checkout,
 * what lies in a repository of the test's own or in the test's j3 [home] is the test's.
 */
internal fun straysInto(around: Path, dir: Path, command: List<String>, environment: Map<String, String>, home: Path? = testHome()): Boolean {
  val start = gitStart(dir, command)
  // A path of the environment is read from the folder the command runs in after its `-C`.
  // By its real folders as far as they exist: an index that is yet to be made lies where its folder really is.
  fun at(path: String): Path {
    // Not made shorter before its links are followed: `link/..` is the folder above what the link leads to.
    val asked = start.from.resolve(path).toAbsolutePath()
    var existing: Path? = asked
    while (existing != null && !Files.exists(existing)) existing = existing.parent
    return if (existing == null || existing == asked) real(asked) else real(existing).resolve(existing.relativize(asked)).normalize()
  }
  fun inRepository(path: Path) = path.startsWith(around)
  // Files are those of the checkout around when the nearest repository above them is that one: a repository of the
  // test's own that lies inside the checkout has its own files.
  // And they lie in that checkout itself: a temporary folder that only finds the repository through a link above it is not of it.
  fun filesOfAround(path: Path) = around.parent?.let { path.startsWith(it) } == true && repositoryOf(path, listOf("git"), emptyMap()) == around
  // Anywhere inside the checkout around, not only under its `.git`: but not what lies in a repository of the test's
  // own there, nor in the j3 home of the test, which holds j3's own index.
  val ownHome = home?.let { real(it) }
  fun inCheckout(path: Path) = inRepository(path) || (ownHome == null || !path.startsWith(ownHome)) && filesOfAround(path)
  if (environment["GIT_OBJECT_DIRECTORY"]?.let { inCheckout(at(it)) } == true) return true
  if (environment["GIT_INDEX_FILE"]?.let { inCheckout(at(it)) } == true) return true
  if (environment["GIT_COMMON_DIR"]?.let { inCheckout(at(it)) } == true) return true
  if ((start.workTree ?: environment["GIT_WORK_TREE"])?.let { filesOfAround(at(it)) } == true) return true
  return !asksOnly(command) && repositoryOf(dir, command, environment) == around
}

/** The j3 home of the test that runs now, as the tests set it; null when none is set. */
private fun testHome(): Path? = System.getProperty("j3.home")?.takeIf { it.isNotEmpty() }?.let { Path.of(it) }

/** The tests that are guarded at this moment, each with the repository around it and what strayed into it. */
private val guarded = java.util.concurrent.CopyOnWriteArrayList<Pair<Path, MutableList<String>>>()
private val guardLock = Any()

/** What stood in the seam before the first guarded test, to be put back after the last. */
@Volatile private var seamBefore: ((String, List<String>, Map<String, String>) -> Unit)? = null

/** Told every command j3 starts while a test is guarded: each guarded test hears of it, whichever test started it. */
private val watch: (String, List<String>, Map<String, String>) -> Unit = { dir, command, environment ->
  seamBefore?.invoke(dir, command, environment)
  if (startsGit(command)) for ((around, strayed) in guarded) {
    if (straysInto(around, Path.of(dir), command, environment)) strayed += "git ${command.drop(1).joinToString(" ")} in $dir"
  }
}

/**
 * Runs [block] and fails when a git command that j3 started while it ran strayed into the repository [around]
 * ([straysInto]). Only what j3 starts counts: what anyone else writes there meanwhile is not looked at. Tests that
 * run at the same time each hear of every command, and the seam is as it was when the last of them ends.
 */
internal fun <T> startingNoGitIn(around: Path?, block: () -> T): T {
  if (around == null) return block()
  val mine = around to java.util.Collections.synchronizedList(ArrayList<String>())
  synchronized(guardLock) {
    if (guarded.isEmpty()) {
      seamBefore = j3.git.processStarting
      j3.git.processStarting = watch
    }
    guarded += mine
  }
  try {
    return block()
  }
  finally {
    synchronized(guardLock) {
      guarded.removeIf { it === mine }
      if (guarded.isEmpty()) {
        // What stood before stays known to a command that is being told of in this moment.
        j3.git.processStarting = seamBefore
      }
    }
    assertEquals(emptyList<String>(), mine.second.toList(), "a test started git in the checkout around it: $around")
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
