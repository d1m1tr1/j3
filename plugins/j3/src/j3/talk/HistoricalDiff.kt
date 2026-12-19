package j3.talk

import j3.changes.junkLine
import j3.changes.namesOf
import j3.checkpoints.Checkpoint
import j3.git.GitRun
import j3.git.GitUnavailable
import j3.git.gitTurn
import j3.git.showGit
import j3.git.textOrNull

private val snapshotId = Regex("[0-9a-f]{40}|[0-9a-f]{64}")
private const val MAX_NAMES_BYTES = 1_048_576
private const val MAX_PATHS = 10_000

/** Compare two saved turns. A failed or incomplete comparison gives no result. */
internal fun historicalPaths(workDir: String, before: Checkpoint, after: Checkpoint): List<String>? {
  if (!snapshotId.matches(before.commit) || !snapshotId.matches(after.commit)) return null
  return try {
    gitTurn(workDir) { turn ->
      if (!turn.isRepository) return@gitTurn null
      fun changes(vararg revisions: String): Map<String, String>? {
        val diff = showGit(
          workDir, "diff-tree", "-r", "-z", "--no-commit-id", "--no-renames", "--no-ext-diff", "--no-textconv",
          "--name-status", *revisions, "--", turn = turn, maxOutputBytes = MAX_NAMES_BYTES,
        )
        return historicalNames(diff)
      }

      val files = changes(before.commit, after.commit) ?: return@gitTurn null
      val possibleJunk = files.keys.filterTo(HashSet()) { files[it] == "A" && junkLine(it) != null }
      if (possibleJunk.isEmpty()) return@gitTurn files.keys.sorted()
      // The checkpoint's parent records the tracked files at the time. The live index can belong to a later turn.
      val sinceParent = changes("--root", after.commit) ?: return@gitTurn null
      files.keys.filterNot { it in possibleJunk && sinceParent[it] == "A" }.sorted()
    }
  }
  catch (_: GitUnavailable) {
    null
  }
}

internal fun historicalNames(diff: GitRun): Map<String, String>? {
  if (!diff.ok || diff.cut || diff.stdout.size > MAX_NAMES_BYTES) return null
  val files = mutableMapOf<String, String>()
  var start = 0
  val bytes = diff.stdout
  while (start < bytes.size) {
    if (files.size >= MAX_PATHS || start + 2 >= bytes.size || bytes[start + 1] != 0.toByte()) return null
    val kind = bytes[start].toInt().toChar()
    if (kind !in "ADMT") return null
    start += 2
    var end = start
    while (end < bytes.size && bytes[end] != 0.toByte()) end++
    if (end == bytes.size || end - start > 4096) return null
    val path = textOrNull(bytes.copyOfRange(start, end)) ?: return null
    if ('\\' in path || ':' in path || namesOf(path)?.none { it.equals(".git", true) } != true) return null
    if (files.put(path, kind.toString()) != null) return null
    start = end + 1
  }
  return files
}
