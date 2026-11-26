package j3.changes

import j3.git.GitUnavailable
import j3.git.runGit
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

/** Everything a thread changed, or the reason it cannot be told. */
data class ThreadChanges(val files: List<FileChange>, val problem: String?) {
  val added: Int get() = files.sumOf { it.added }
  val removed: Int get() = files.sumOf { it.removed }
  val uncommittedFiles: Int get() = files.count { !it.committed }
}

/**
 * Reads what changed in a thread's folder since its starting commit, committed or not. Agents often commit on their
 * own, so "uncommitted changes" alone would show nothing to review; this is base-to-working-tree in one list.
 *
 * Reading only: nothing here stages, commits or otherwise changes the repository.
 */
class ChangesReader(private val worktrees: WorktreeManager = WorktreeManager()) {
  fun read(workDir: String, baseCommit: String?): ThreadChanges {
    fun problem(text: String) = ThreadChanges(emptyList(), text)
    if (baseCommit == null) return problem("This thread has no starting point recorded, so its changes cannot be listed.")
    try {
      if (!worktrees.isRepository(workDir)) return problem("$workDir is not a git repository.")
      if (!runGit(workDir, "cat-file", "-e", "$baseCommit^{commit}").ok) {
        return problem("The commit this thread started from (${baseCommit.take(8)}) is no longer in the repository.")
      }

      // Which files have anything uncommitted: staged, unstaged or untracked.
      val dirty = HashSet<String>()
      val status = runGit(workDir, "status", "--porcelain", "-z", "--untracked-files=all").fields()
      var i = 0
      while (i < status.size) {
        val entry = status[i]
        if (entry.length > 3) dirty += entry.substring(3)
        // A rename or copy is followed by the path it came from, which is not an entry of its own.
        i += if (entry.startsWith("R") || entry.startsWith("C")) 2 else 1
      }

      val kinds = HashMap<String, ChangeKind>()
      val names = runGit(workDir, "diff", "--name-status", "-z", "--no-renames", baseCommit).fields()
      for (pair in names.chunked(2)) {
        if (pair.size < 2) continue
        kinds[pair[1]] = when (pair[0].firstOrNull()) { 'A' -> ChangeKind.ADDED; 'D' -> ChangeKind.DELETED; else -> ChangeKind.MODIFIED }
      }

      val files = ArrayList<FileChange>()
      for (record in runGit(workDir, "diff", "--numstat", "-z", "--no-renames", baseCommit).fields()) {
        val parts = record.split('\t', limit = 3)
        if (parts.size < 3) continue
        val (added, removed, path) = parts
        val binary = added == "-"
        files += FileChange(path, kinds[path] ?: ChangeKind.MODIFIED, added.toIntOrNull() ?: 0, removed.toIntOrNull() ?: 0, binary, path !in dirty)
      }

      // Files git does not track yet are not in the diff at all; they are new files in full.
      for (path in runGit(workDir, "ls-files", "--others", "--exclude-standard", "-z").fields()) {
        val lines = countLines(Path.of(workDir, path))
        files += FileChange(path, ChangeKind.ADDED, lines ?: 0, 0, binary = lines == null, committed = false)
      }
      return ThreadChanges(files.sortedBy { it.path }, null)
    }
    catch (_: GitUnavailable) {
      return problem("git was not found, so changes cannot be listed.")
    }
  }

  /** The file as it was at [baseCommit]. Null when it did not exist then, is binary, or is larger than [maxBytes]. */
  fun before(workDir: String, baseCommit: String, path: String, maxBytes: Int = MAX_TEXT_BYTES): String? {
    try {
      if (!worktrees.isRepository(workDir)) return null
      val size = runGit(workDir, "cat-file", "-s", "$baseCommit:$path").takeIf { it.ok }?.output?.toLongOrNull() ?: return null
      if (size > maxBytes) return null
      val content = runGit(workDir, "show", "$baseCommit:$path").takeIf { it.ok }?.stdout ?: return null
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

  private fun looksBinary(bytes: ByteArray): Boolean {
    for (index in 0 until minOf(bytes.size, BINARY_SNIFF_BYTES)) if (bytes[index] == 0.toByte()) return true
    return false
  }

  private companion object {
    const val MAX_TEXT_BYTES = 1_000_000
    const val BINARY_SNIFF_BYTES = 8_000
  }
}
