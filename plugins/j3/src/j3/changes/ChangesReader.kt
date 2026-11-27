package j3.changes

import j3.git.GitUnavailable
import j3.git.oneGitAtATime
import j3.git.showGit
import j3.worktrees.WorktreeManager
import java.nio.file.Files
import java.nio.file.Path

enum class ChangeKind { ADDED, MODIFIED, DELETED }

/**
 * One file a thread changed, measured from the commit the thread started at to the file as it is now.
 * [path] is relative to the thread's folder. [committed] is true when nothing about the file is uncommitted, that is,
 * its whole change is already in commits made since the thread started.
 */
data class FileChange(val path: String, val kind: ChangeKind, val added: Int, val removed: Int, val binary: Boolean, val committed: Boolean)

/** Everything a thread changed, or the reason it cannot be told. [notListed] files were changed too but are left out of a very long list. */
data class ThreadChanges(
  val files: List<FileChange>, val problem: String?, val notListed: Int = 0,
  /** Listed new files that are text, as far as can be told, whose lines could not be counted: too large, or unreadable. */
  val uncounted: Int = 0,
  /** The commit the files were measured from. Null when the changes could not be read. */
  val base: String? = null,
) {
  val added: Int get() = files.sumOf { it.added }
  val removed: Int get() = files.sumOf { it.removed }
  val uncommittedFiles: Int get() = files.count { !it.committed }
}

/**
 * The lines added and removed in all of [changes]; null when that is not known, or would be short: the changes could
 * not be read, some files are not listed, or the lines of a file could not be counted.
 */
fun lineTotals(changes: ThreadChanges): Pair<Int, Int>? =
  if (changes.problem != null || changes.notListed > 0 || changes.uncounted > 0) null else changes.added to changes.removed

/**
 * Reads what changed in a thread's folder since its starting commit, committed or not. Agents often commit on their
 * own, so "uncommitted changes" alone would show nothing to review; this is base-to-working-tree in one list.
 *
 * Reading only: nothing here stages, commits or otherwise changes the repository. Nothing the repository or the user
 * set git up to run is run ([showGit]): no file-system monitor, no filter, no program that compares or converts.
 * A file that a filter would convert is compared as it is in the folder. A submodule is listed when it is at another
 * commit; what is changed inside it is not looked at, because that would run git with the submodule's own settings.
 */
class ChangesReader(
  private val worktrees: WorktreeManager = WorktreeManager(),
  /** The most git may print for one list. A list that is longer is a problem, not a part of a list. */
  private val maxOutputBytes: Int = j3.git.GIT_MAX_OUTPUT_BYTES,
) {
  fun read(workDir: String, baseCommit: String?): ThreadChanges = oneGitAtATime(workDir) { readNow(workDir, baseCommit) }

  /**
   * What is not committed: the last commit to the working tree, with the files git does not track yet. The answer's
   * [ThreadChanges.base] is that commit.
   */
  fun readUncommitted(workDir: String): ThreadChanges = oneGitAtATime(workDir) {
    try {
      if (!worktrees.isRepository(workDir)) return@oneGitAtATime ThreadChanges(emptyList(), "$workDir is not a git repository.")
      val head = showGit(workDir, "rev-parse", "--verify", "--quiet", "HEAD^{commit}")
      if (!head.ok) return@oneGitAtATime ThreadChanges(emptyList(), "This repository has no commit yet, so there is nothing to compare with.")
      readNow(workDir, head.output)
    }
    catch (_: GitUnavailable) {
      ThreadChanges(emptyList(), "git was not found, so changes cannot be listed.")
    }
  }

  private fun readNow(workDir: String, baseCommit: String?): ThreadChanges {
    fun problem(text: String) = ThreadChanges(emptyList(), text)
    try {
      // First, because it explains the other two: a folder that is not a repository has no starting commit either.
      if (!worktrees.isRepository(workDir)) return problem("$workDir is not a git repository.")
      if (baseCommit == null) return problem("This thread has no starting point recorded, so its changes cannot be listed.")
      // A commit id and nothing else: this value goes onto git's command line.
      if (!COMMIT_ID.matches(baseCommit)) return problem("This thread's starting point is not a commit id, so its changes cannot be listed.")
      if (!showGit(workDir, "cat-file", "-e", "$baseCommit^{commit}").ok) {
        return problem("The commit this thread started from (${baseCommit.take(8)}) is no longer in the repository.")
      }
      // A git command that fails must not look like "nothing changed".
      fun failed(run: j3.git.GitRun) = problem("git could not list this thread's changes: ${run.reason()}")

      // What is uncommitted, and which files git does not track yet. Renames are reported as a delete and an add
      // everywhere here, so every entry is exactly one path.
      val status = showGit(workDir, "status", "--porcelain", "-z", "--no-renames", "--untracked-files=all", SUBMODULES, maxOutputBytes = maxOutputBytes)
      if (!status.ok) return failed(status)
      val dirty = HashSet<String>()
      val untracked = ArrayList<String>()
      for (entry in status.fields()) {
        if (entry.length <= 3) continue
        val path = entry.substring(3)
        dirty += path
        if (entry.startsWith("??")) untracked += path
      }

      // The trailing "--" tells git the id is a revision even if a file happens to have the same name.
      val names = showGit(workDir, "diff", *QUIET_DIFF, "--name-status", "-z", "--no-renames", baseCommit, "--", maxOutputBytes = maxOutputBytes)
      if (!names.ok) return failed(names)
      val kinds = HashMap<String, ChangeKind>()
      for (pair in names.fields().chunked(2)) {
        if (pair.size < 2) continue
        kinds[pair[1]] = when (pair[0].firstOrNull()) { 'A' -> ChangeKind.ADDED; 'D' -> ChangeKind.DELETED; else -> ChangeKind.MODIFIED }
      }
      val counts = showGit(workDir, "diff", *QUIET_DIFF, "--numstat", "-z", "--no-renames", baseCommit, "--", maxOutputBytes = maxOutputBytes)
      if (!counts.ok) return failed(counts)

      val byPath = HashMap<String, FileChange>()
      for (record in counts.fields()) {
        val parts = record.split('\t', limit = 3)
        if (parts.size < 3) continue
        val (added, removed, path) = parts
        byPath[path] = FileChange(path, kinds[path] ?: ChangeKind.MODIFIED, added.toIntOrNull() ?: 0, removed.toIntOrNull() ?: 0, added == "-", path !in dirty)
      }
      // Untracked files are not in the diff at all. Only as many as will be shown are opened to count their lines:
      // an unignored dependency folder can hold tens of thousands of files.
      val paths = (byPath.keys + untracked).distinct().sorted()
      val listed = paths.take(MAX_LISTED)
      val files = ArrayList<FileChange>()
      var uncounted = 0
      for (path in listed) {
        val tracked = byPath[path]
        if (path !in untracked) {
          tracked?.let { files += it }
          continue
        }
        val lines = countLines(Path.of(workDir, path))
        if (lines == null && !knownBinary(Path.of(workDir, path))) uncounted++
        files += if (tracked != null) {
          // Deleted in a commit and written again since: one changed file, not a deletion plus a new file.
          FileChange(path, ChangeKind.MODIFIED, lines ?: 0, tracked.removed, binary = lines == null, committed = false)
        }
        else {
          FileChange(path, ChangeKind.ADDED, lines ?: 0, 0, binary = lines == null, committed = false)
        }
      }
      return ThreadChanges(files, null, notListed = paths.size - listed.size, uncounted = uncounted, base = baseCommit)
    }
    catch (_: GitUnavailable) {
      return problem("git was not found, so changes cannot be listed.")
    }
  }

  /** The file as it was at [baseCommit]. Null when it did not exist then, is binary, or is larger than [maxBytes]. */
  fun before(workDir: String, baseCommit: String, path: String, maxBytes: Int = MAX_TEXT_BYTES): String? = oneGitAtATime(workDir) {
    beforeNow(workDir, baseCommit, path, maxBytes)
  }

  private fun beforeNow(workDir: String, baseCommit: String, path: String, maxBytes: Int): String? {
    try {
      if (!worktrees.isRepository(workDir)) return null
      val size = showGit(workDir, "cat-file", "-s", "$baseCommit:$path").takeIf { it.ok }?.output?.toLongOrNull() ?: return null
      if (size > maxBytes) return null
      val content = showGit(workDir, "show", "--no-ext-diff", "--no-textconv", "$baseCommit:$path").takeIf { it.ok }?.stdout ?: return null
      if (looksBinary(content)) return null
      return content.decodeToString()
    }
    catch (_: GitUnavailable) {
      return null
    }
  }

  /** Lines in a text file; null when the file is binary, too large to treat as text, or unreadable. */
  private fun countLines(file: Path): Int? {
    return try {
      if (!Files.isRegularFile(file) || Files.size(file) > MAX_TEXT_BYTES) return null
      val bytes = Files.readAllBytes(file)
      if (looksBinary(bytes)) return null
      val breaks = bytes.count { it == '\n'.code.toByte() }
      if (bytes.isNotEmpty() && bytes.last() != '\n'.code.toByte()) breaks + 1 else breaks
    }
    catch (_: Exception) {
      null
    }
  }

  /** True when the start of the file can be read and shows it is not text. A file that cannot be read is not known to be. */
  private fun knownBinary(file: Path): Boolean = try {
    Files.isRegularFile(file) && Files.newInputStream(file).use { looksBinary(it.readNBytes(BINARY_SNIFF_BYTES)) }
  }
  catch (_: Exception) {
    false
  }

  private fun looksBinary(bytes: ByteArray): Boolean {
    for (index in 0 until minOf(bytes.size, BINARY_SNIFF_BYTES)) if (bytes[index] == 0.toByte()) return true
    return false
  }

  private companion object {
    const val MAX_TEXT_BYTES = 1_000_000
    const val BINARY_SNIFF_BYTES = 8_000
    const val MAX_LISTED = 200
    val COMMIT_ID = Regex("[0-9a-fA-F]{7,64}")
    const val SUBMODULES = "--ignore-submodules=dirty"
    val QUIET_DIFF = arrayOf("--no-ext-diff", "--no-textconv", SUBMODULES)
  }
}
