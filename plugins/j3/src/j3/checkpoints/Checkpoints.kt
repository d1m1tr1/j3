package j3.checkpoints

import j3.J3Paths
import j3.git.GitRun
import j3.git.GitUnavailable
import j3.git.oneGitAtATime
import j3.git.runGit
import j3.worktrees.WorktreeManager
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.UUID
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/** One snapshot of a thread's folder: the ref `refs/j3/<thread>/<index>` and the commit it names. */
data class Checkpoint(val index: Int, val commit: String, val label: String, val takenAt: Long)

/**
 * What a restore did. [restored] files were written and [deleted] files removed. [safety] is the snapshot of the folder
 * as it was before. [skipped] paths were left as they are: a file git ignores lies there, or a repository of its own.
 * [problem] says why the restore stopped before its end; null when it did not.
 */
data class RestoreResult(val restored: Int, val deleted: Int, val safety: Checkpoint, val skipped: List<String> = emptyList(), val problem: String? = null)

/**
 * Snapshots of the folder [workDir] of the thread [threadId], kept as commits under `refs/j3/<threadId>/`.
 *
 * A snapshot changes nothing the user sees in the repository. The files are read into an index of j3's own, a file
 * under [tmp] that is removed afterwards. The repository's index, `HEAD`, branches, stash and files are not written.
 * Files that git ignores are in no snapshot.
 *
 * No program that the repository's or the user's git settings name is started: hooks, the file-system monitor and
 * filters (Git LFS is one) are switched off for every command. A file that has a filter is kept as the bytes on disk.
 *
 * Every command names the repository it is for: none looks for one in the folders above.
 *
 * Every function runs git and waits for it: call none of them on the UI thread. A folder that is not the top of a
 * checkout has no snapshots.
 */
class Checkpoints(
  private val threadId: String, private val workDir: Path, private val tmp: Path = J3Paths.home().resolve("tmp"),
  private val worktrees: WorktreeManager = WorktreeManager(),
) {
  private val dir = workDir.toString()
  private val refs = "refs/j3/$threadId/"

  /** A seam for tests: runs after the folder was found to be a checkout and before the first command of an operation. */
  internal var afterCheck: (() -> Unit)? = null

  /** Whether snapshots can be kept for this thread here: the id is safe in a ref name and the folder is the top of a checkout. */
  private fun usable(): Boolean = SAFE_ID.matches(threadId) && try { worktrees.isRepository(dir) } catch (_: Exception) { false }

  /**
   * The environment that ties every command to the repository of this folder and to no other. Git otherwise looks
   * for a repository in the folders above: when `.git` goes away between two commands, the next one would act on
   * whatever repository lies around the folder. Null when the folder has no repository of its own.
   */
  private fun pinned(): Map<String, String>? {
    val dotGit = workDir.resolve(".git")
    val gitDir = try {
      when {
        Files.isDirectory(dotGit) -> dotGit.toRealPath()
        // A worktree: a file that names where its part of the repository is.
        Files.isRegularFile(dotGit) && Files.size(dotGit) < 4096 ->
          Files.readString(dotGit).lineSequence().firstOrNull()?.takeIf { it.startsWith("gitdir: ") }?.let { workDir.resolve(it.removePrefix("gitdir: ").trim()).toRealPath() }
        else -> null
      }
    }
    catch (_: Exception) {
      null
    } ?: return null
    return mapOf("GIT_DIR" to gitDir.toString(), "GIT_WORK_TREE" to workDir.toRealPath().toString())
  }

  /**
   * Takes a snapshot named [label]. Null when the folder is not the top of a checkout, or git failed. When the folder
   * is as the newest snapshot has it, no snapshot is made and that one is returned.
   */
  fun snapshot(label: String): Checkpoint? = guarded(null) { snapshot(it, label) }

  private fun snapshot(settings: Map<String, String>, label: String): Checkpoint? {
    val tree = writeTree(settings) ?: return null
    val newest = list(settings).lastOrNull()
    if (newest != null && treeOf(settings, newest.commit) == tree) return newest
    val head = git(settings, "rev-parse", "--verify", "--quiet", "HEAD^{commit}").takeIf { it.ok }?.output
    val seconds = System.currentTimeMillis() / 1000
    val who = mapOf(
      "GIT_AUTHOR_NAME" to "j3", "GIT_AUTHOR_EMAIL" to "j3@localhost", "GIT_AUTHOR_DATE" to "$seconds +0000",
      "GIT_COMMITTER_NAME" to "j3", "GIT_COMMITTER_EMAIL" to "j3@localhost", "GIT_COMMITTER_DATE" to "$seconds +0000",
    )
    val subject = label.replace(Regex("\\s+"), " ").trim().ifEmpty { "snapshot" }
    // The parent is the user's commit, never an older snapshot: a snapshot that is dropped then takes its files with it.
    val parent = if (head == null) emptyArray() else arrayOf("-p", head)
    val commit = git(settings + who, "commit-tree", tree, *parent, "-m", subject).takeIf { it.ok }?.output?.takeIf { OBJECT_ID.matches(it) } ?: return null
    val index = (newest?.index ?: -1) + 1
    // The empty old value: the ref must not exist yet.
    if (!git(settings, "update-ref", "$refs$index", commit, "").ok) return null
    return Checkpoint(index, commit, subject, seconds * 1000)
  }

  /** The thread's snapshots, oldest first. */
  fun list(): List<Checkpoint> = guarded(emptyList()) { list(it) }

  private fun list(settings: Map<String, String>): List<Checkpoint> {
    val listed = git(settings, "for-each-ref", "--format=%(refname)%00%(objectname)%00%(committerdate:unix)%00%(contents:subject)%00", refs)
    if (!listed.ok) return emptyList()
    return listed.stdout.decodeToString().split('\u0000').map { it.trim('\n') }.chunked(4).mapNotNull { fields ->
      if (fields.size < 4) return@mapNotNull null
      val index = fields[0].removePrefix(refs).toIntOrNull() ?: return@mapNotNull null
      if (fields[0] != "$refs$index" || !OBJECT_ID.matches(fields[1])) return@mapNotNull null
      Checkpoint(index, fields[1], fields[3], (fields[2].toLongOrNull() ?: 0) * 1000)
    }.sortedBy { it.index }
  }

  /** The paths that differ between two snapshots. Empty when git cannot say. */
  fun changedPaths(from: Checkpoint, to: Checkpoint): List<String> = guarded(emptyList()) { settings ->
    git(settings, "diff-tree", "-r", "-z", "--no-renames", "--no-ext-diff", "--name-only", from.commit, to.commit).takeIf { it.ok }?.fields() ?: emptyList()
  }

  /** Removes every snapshot of the thread. The files they held go when git next tidies up. False when nothing could be looked at. */
  fun deleteAll(): Boolean = guarded(false) { settings ->
    for (checkpoint in list(settings)) git(settings, "update-ref", "-d", "$refs${checkpoint.index}")
    true
  }

  /**
   * Keeps at most [cap] snapshots: the oldest are dropped first, never one whose number is in [keep]. More than
   * [cap] stay when the rest are all in [keep].
   */
  fun prune(keep: Set<Int>, cap: Int = MAX_CHECKPOINTS) {
    guarded(Unit) { settings ->
      val all = list(settings)
      // The newest is never dropped: the next snapshot is numbered after it and compared with it.
      val droppable = all.dropLast(1).filter { it.index !in keep }
      for (checkpoint in droppable.take((all.size - cap).coerceAtLeast(0))) git(settings, "update-ref", "-d", "$refs${checkpoint.index}", checkpoint.commit)
    }
  }

  /**
   * Puts the files of the folder back to how [target] has them. First a snapshot of the folder as it is now is
   * taken ("before restore") and handed to [onSafety]: restoring that one undoes this. Only then is a file written.
   *
   * A file is written or deleted only when the two snapshots differ in it. So a file that git ignores is not
   * touched. Where such a file lies in the way of a file of [target], it stays and the path is in
   * [RestoreResult.skipped]. A repository inside the folder is skipped too. Every path is checked to lie inside the
   * folder, with no link on the way to it. A link is put back as a link. The files are written by
   * `git checkout-index` from an index of j3's own that holds the tree of [target], with every filter off.
   * The repository's index and `HEAD` are not written.
   *
   * Null when nothing was done: [target] is not a snapshot of this thread, or the folder could not be snapshotted.
   * The caller makes sure that no turn runs.
   */
  fun restore(target: Checkpoint, onSafety: (Checkpoint) -> Unit = {}): RestoreResult? = guarded(null) { settings ->
    if (list(settings).none { it == target }) return@guarded null
    val safety = snapshot(settings, "before restore") ?: return@guarded null
    onSafety(safety)
    val raw = git(settings, "diff-tree", "-r", "-z", "--no-renames", "--no-ext-diff", safety.commit, target.commit)
    if (!raw.ok) return@guarded RestoreResult(0, 0, safety, problem = raw.reason())
    val root = workDir.toRealPath()
    val skipped = ArrayList<String>()
    val deletions = ArrayList<Pair<String, Path>>()
    val writes = ArrayList<Triple<String, Path, Boolean>>()
    val fields = raw.fields()
    // A repository inside the folder, in either snapshot: nothing at it or below it is touched.
    val nested = (0 until fields.size - 1 step 2).filter { n -> fields[n].removePrefix(":").split(' ').take(2).any { it == GITLINK } }.map { fields[it + 1] }
    for (n in 0 until fields.size - 1 step 2) {
      // ":<mode before> <mode after> <id before> <id after> <status>", then the path.
      val facts = fields[n].removePrefix(":").split(' ')
      val path = fields[n + 1]
      if (facts.size < 5) return@guarded RestoreResult(0, 0, safety, problem = "git listed the changes in a form j3 does not know.")
      val file = inside(root, path)
      when {
        // A repository inside the folder is not j3's to change, and a path that leaves the folder is nobody's.
        file == null || facts[0] == GITLINK || facts[1] == GITLINK || nested.any { path.startsWith("$it/") } || insideNested(root, file) -> skipped += path
        facts[4] == "D" -> deletions += path to file
        else -> writes += Triple(path, file, facts[4] == "A")
      }
    }
    var deleted = 0
    for ((path, file) in deletions) {
      try {
        when {
          !leadsThroughFolders(root, file) -> skipped += path
          Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS) -> skipped += path
          Files.deleteIfExists(file) -> {
            deleted++
            removeEmptyFolders(root, file.parent)
          }
        }
      }
      catch (_: IOException) {
        skipped += path
      }
    }
    val clear = ArrayList<String>()
    for ((path, file, added) in writes) {
      val free = try {
        when {
          !leadsThroughFolders(root, file) -> false
          // An empty folder where a file goes makes way. One that still holds something holds files git ignores.
          Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS) -> Files.list(file).use { it.findAny().isEmpty } && Files.deleteIfExists(file)
          // The snapshot of the folder as it is does not have this file, and it is there: git ignores it. It stays.
          added -> !Files.exists(file, LinkOption.NOFOLLOW_LINKS)
          else -> true
        }
      }
      catch (_: IOException) {
        false
      }
      if (free) clear += path else skipped += path
    }
    var restored = 0
    var problem: String? = null
    if (clear.isNotEmpty()) withIndex { index ->
      val own = settings + index
      val read = git(own, "read-tree", target.commit)
      if (!read.ok) {
        problem = read.reason()
        return@withIndex
      }
      // The paths go on the command line, a part at a time: a command line has a longest length.
      var from = 0
      while (from < clear.size) {
        var to = from
        var length = 0
        while (to < clear.size && to - from < PATHS_AT_ONCE && length < PATH_BYTES_AT_ONCE) length += clear[to++].length * 3
        val out = git(own, "checkout-index", "--force", "--", *clear.subList(from, to).toTypedArray())
        if (!out.ok) {
          problem = out.reason()
          return@withIndex
        }
        restored += to - from
        from = to
      }
    }
    RestoreResult(restored, deleted, safety, skipped, problem)
  }

  /** [path] of a snapshot as a file inside [root]; null when it is not a plain path that stays inside the folder. */
  private fun inside(root: Path, path: String): Path? {
    val parts = path.split('/')
    if (path.isEmpty() || path.startsWith("/") || parts.any { it.isEmpty() || it == "." || it == ".." || it.equals(".git", ignoreCase = true) }) return null
    val file = try { root.resolve(path).normalize() } catch (_: java.nio.file.InvalidPathException) { return null }
    return file.takeIf { it.startsWith(root) && it != root }
  }

  /** Whether a folder between [root] and [file] is a repository of its own: it has a `.git`. */
  private fun insideNested(root: Path, file: Path): Boolean {
    var folder = file.parent
    while (folder != null && folder != root && folder.startsWith(root)) {
      if (Files.exists(folder.resolve(".git"), LinkOption.NOFOLLOW_LINKS)) return true
      folder = folder.parent
    }
    return false
  }

  /** Whether every folder between [root] and [file] that exists is a real folder: not a link, which leads elsewhere, and not a file. */
  private fun leadsThroughFolders(root: Path, file: Path): Boolean {
    var folder = file.parent
    while (folder != null && folder != root) {
      if (!folder.startsWith(root)) return false
      if (Files.exists(folder, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) return false
      folder = folder.parent
    }
    return folder == root
  }

  /** Removes [folder] and the folders above it, below [root], for as long as they are empty. */
  private fun removeEmptyFolders(root: Path, folder: Path?) {
    var current = folder
    while (current != null && current != root && current.startsWith(root)) {
      try {
        if (!Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS) || Files.list(current).use { it.findAny().isPresent }) return
        Files.delete(current)
      }
      catch (_: IOException) {
        return
      }
      current = current.parent
    }
  }

  /** The tree of [commit]; null when git cannot say. */
  private fun treeOf(settings: Map<String, String>, commit: String): String? = git(settings, "rev-parse", "--verify", "--quiet", "$commit^{tree}").takeIf { it.ok }?.output

  /**
   * Writes the folder as it is now into the repository as a tree and returns its id. The files are read into an index
   * of j3's own that starts from `HEAD`. Null when git failed.
   */
  private fun writeTree(settings: Map<String, String>): String? {
    return withIndex { index ->
      val own = settings + index
      val head = git(settings, "rev-parse", "--verify", "--quiet", "HEAD^{commit}").takeIf { it.ok }?.output
      if (head != null && !git(own, "read-tree", head).ok) return@withIndex null
      if (!git(own, "add", "-A").ok) return@withIndex null
      git(own, "write-tree").takeIf { it.ok }?.output?.takeIf { OBJECT_ID.matches(it) }
    }
  }

  /** Runs [block] with the environment that names an index of j3's own, in a folder that is removed afterwards. */
  @OptIn(ExperimentalPathApi::class)
  private fun <T> withIndex(block: (Map<String, String>) -> T): T {
    Files.createDirectories(tmp)
    val own = Files.createDirectory(tmp.resolve("index-${UUID.randomUUID()}"))
    try {
      return block(mapOf("GIT_INDEX_FILE" to own.resolve("index").toString()))
    }
    finally {
      try { own.deleteRecursively() } catch (_: Exception) {}
    }
  }

  /**
   * The settings every command of a snapshot runs with, as environment: no hooks, no file-system monitor, and every
   * filter the repository or the user has set up switched off. Null when the settings cannot be read: then nothing runs.
   */
  private fun settings(pinned: Map<String, String>): Map<String, String>? {
    val listed = runGit(dir, "config", "-z", "--name-only", "--get-regexp", "^filter\\.", extraEnvironment = pinned, unset = ELSEWHERE)
    // The command ends with 1 when nothing matches.
    if (!listed.ok && (listed.stdout.isNotEmpty() || listed.errors.isNotEmpty())) return null
    val filters = listed.fields().mapNotNull { key -> key.removePrefix("filter.").substringBeforeLast('.', "").ifEmpty { null } }.toSortedSet()
    val pairs = ArrayList<Pair<String, String>>()
    pairs += "core.hooksPath" to "/dev/null"
    pairs += "core.fsmonitor" to "false"
    pairs += "advice.addEmbeddedRepo" to "false"
    // Links are kept as links and programs as programs, and line ends are not rewritten, whatever the user has set.
    pairs += "core.symlinks" to "true"
    pairs += "core.fileMode" to "true"
    pairs += "core.autocrlf" to "false"
    pairs += "core.safecrlf" to "false"
    for (name in filters) {
      pairs += "filter.$name.clean" to ""
      pairs += "filter.$name.smudge" to ""
      pairs += "filter.$name.process" to ""
      pairs += "filter.$name.required" to "false"
    }
    val environment = HashMap(pinned)
    environment["GIT_CONFIG_COUNT"] = pairs.size.toString()
    pairs.forEachIndexed { n, (key, value) ->
      environment["GIT_CONFIG_KEY_$n"] = key
      environment["GIT_CONFIG_VALUE_$n"] = value
    }
    return environment
  }

  private fun git(environment: Map<String, String>, vararg args: String): GitRun = runGit(dir, *args, extraEnvironment = environment, unset = ELSEWHERE)

  /**
   * Runs [block] while no other git command of j3 runs in the folder, if the folder can have snapshots. [otherwise]
   * when it cannot, or git is not installed.
   */
  private fun <T> guarded(otherwise: T, block: (settings: Map<String, String>) -> T): T {
    if (!Files.isDirectory(workDir)) return otherwise
    return try {
      oneGitAtATime(dir) {
        val pinned = if (usable()) pinned() else null
        if (pinned != null) afterCheck?.invoke()
        val settings = pinned?.let { settings(it) }
        if (settings == null) otherwise else block(settings)
      }
    }
    catch (_: GitUnavailable) {
      otherwise
    }
  }

  companion object {
    /** How many snapshots a thread keeps. */
    const val MAX_CHECKPOINTS = 50
    /** Variables of this process that would send a command's objects, refs or settings to another place than the pinned repository. */
    private val ELSEWHERE = setOf(
      "GIT_COMMON_DIR", "GIT_OBJECT_DIRECTORY", "GIT_ALTERNATE_OBJECT_DIRECTORIES", "GIT_NAMESPACE", "GIT_CONFIG_PARAMETERS", "GIT_CONFIG",
      "GIT_ATTR_SOURCE", "GIT_SHALLOW_FILE", "GIT_GRAFT_FILE", "GIT_REPLACE_REF_BASE", "GIT_PREFIX", "GIT_EXTERNAL_DIFF",
    )
    private const val GITLINK = "160000"
    private const val PATHS_AT_ONCE = 200
    private const val PATH_BYTES_AT_ONCE = 60_000
    private val SAFE_ID = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,99}")
    private val OBJECT_ID = Regex("[0-9a-f]{40,64}")
  }
}
