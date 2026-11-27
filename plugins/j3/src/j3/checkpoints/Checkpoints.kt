package j3.checkpoints

import j3.J3Paths
import j3.git.GitRun
import j3.git.GitUnavailable
import j3.git.oneGitAtATime
import j3.git.runGit
import j3.worktrees.WorktreeManager
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/** One snapshot of a thread's folder: the ref `refs/j3/<thread>/<index>` and the commit it names. */
data class Checkpoint(val index: Int, val commit: String, val label: String, val takenAt: Long)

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
  fun snapshot(label: String): Checkpoint? = guarded(null) { settings ->
    val tree = writeTree(settings) ?: return@guarded null
    val newest = list(settings).lastOrNull()
    if (newest != null && treeOf(settings, newest.commit) == tree) return@guarded newest
    val head = git(settings, "rev-parse", "--verify", "--quiet", "HEAD^{commit}").takeIf { it.ok }?.output
    val seconds = System.currentTimeMillis() / 1000
    val who = mapOf(
      "GIT_AUTHOR_NAME" to "j3", "GIT_AUTHOR_EMAIL" to "j3@localhost", "GIT_AUTHOR_DATE" to "$seconds +0000",
      "GIT_COMMITTER_NAME" to "j3", "GIT_COMMITTER_EMAIL" to "j3@localhost", "GIT_COMMITTER_DATE" to "$seconds +0000",
    )
    val subject = label.replace(Regex("\\s+"), " ").trim().ifEmpty { "snapshot" }
    // The parent is the user's commit, never an older snapshot: a snapshot that is dropped then takes its files with it.
    val parent = if (head == null) emptyArray() else arrayOf("-p", head)
    val commit = git(settings + who, "commit-tree", tree, *parent, "-m", subject).takeIf { it.ok }?.output?.takeIf { OBJECT_ID.matches(it) } ?: return@guarded null
    val index = (newest?.index ?: -1) + 1
    // The empty old value: the ref must not exist yet.
    if (!git(settings, "update-ref", "$refs$index", commit, "").ok) return@guarded null
    Checkpoint(index, commit, subject, seconds * 1000)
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
    val listed = runGit(dir, "config", "-z", "--name-only", "--get-regexp", "^filter\\.", extraEnvironment = pinned)
    // The command ends with 1 when nothing matches.
    if (!listed.ok && (listed.stdout.isNotEmpty() || listed.errors.isNotEmpty())) return null
    val filters = listed.fields().mapNotNull { key -> key.removePrefix("filter.").substringBeforeLast('.', "").ifEmpty { null } }.toSortedSet()
    val pairs = ArrayList<Pair<String, String>>()
    pairs += "core.hooksPath" to "/dev/null"
    pairs += "core.fsmonitor" to "false"
    pairs += "advice.addEmbeddedRepo" to "false"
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

  private fun git(environment: Map<String, String>, vararg args: String): GitRun = runGit(dir, *args, extraEnvironment = environment)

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
    private val SAFE_ID = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,99}")
    private val OBJECT_ID = Regex("[0-9a-f]{40,64}")
  }
}
