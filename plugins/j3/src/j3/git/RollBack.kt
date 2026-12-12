package j3.git

import j3.changes.FileChange
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFileAttributes
import java.security.MessageDigest

const val ROLL_BACK_NOT_IN_GIT = "This file is not in Git."
const val ROLL_BACK_SAME = "This file is as it is in the last commit."

/**
 * Why Roll Back is dim for a file with [change], from memory alone; null when it can be tried and the read of
 * `HEAD` decides. [changesKnown] says whether the changes were read; [listWhole] whether their list was not cut.
 * The colours are about the start of the thread, not the last commit: a green file can be in Git.
 */
fun rollBackOffer(change: FileChange?, changesKnown: Boolean, listWhole: Boolean): String? = when {
  change == null -> ROLL_BACK_SAME.takeIf { changesKnown && listWhole }
  // An added file can have been committed since and changed again: only one that no commit has is known to be not in Git.
  change.untracked -> ROLL_BACK_NOT_IN_GIT
  change.committed -> ROLL_BACK_SAME
  else -> null
}

/**
 * What the file at [path] of the repository [repository] (its real top) was when the question was asked: whether the
 * last commit has it as a file ([inCommit]), whether it differs from it in the index or on the disk ([differs]), and
 * [seen]: the last commit, the entry of the index, and the kind, key, mode, size, time and bytes of what lies on the
 * disk. Roll Back acts only when [seen] is still so.
 */
internal data class RollBackFacts(val repository: String, val path: String, val inCommit: Boolean, val differs: Boolean, val seen: String)

/**
 * The paths are taken as they are, not as patterns. And git looks for no repository above [top]: a folder that is no
 * repository any more is not acted on by the repository around it.
 */
private fun environment(top: Path): Map<String, String> =
  mapOf("GIT_LITERAL_PATHSPECS" to "1") + (top.parent?.let { mapOf("GIT_CEILING_DIRECTORIES" to it.toString()) } ?: emptyMap())

/** What lies at [file], no link followed: kind, file key, mode, size, time to the nanosecond and the bytes; "gone" for nothing there. */
private fun stamp(file: Path): String {
  val seen = try {
    try {
      Files.readAttributes(file, PosixFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    }
    catch (_: UnsupportedOperationException) {
      Files.readAttributes(file, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    }
  }
  catch (_: NoSuchFileException) {
    return "gone"
  }
  val kind = when {
    seen.isSymbolicLink -> "link"
    seen.isDirectory -> return "folder"
    seen.isRegularFile -> "file"
    else -> return "other"
  }
  val mode = (seen as? PosixFileAttributes)?.permissions()?.sorted()?.joinToString(",") ?: ""
  val digest = MessageDigest.getInstance("SHA-256")
  if (kind == "link") digest.update(Files.readSymbolicLink(file).toString().toByteArray())
  else Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use { input ->
    val buffer = ByteArray(64 * 1024)
    while (true) {
      val read = input.read(buffer)
      if (read < 0) break
      digest.update(buffer, 0, read)
    }
  }
  val bytes = digest.digest().joinToString("") { "%02x".format(it) }
  return "$kind ${seen.fileKey()} $mode ${seen.size()} ${seen.lastModifiedTime().toInstant()} $bytes"
}

/** The file of [path] below [top], when each folder on the way is a folder and no link; null when one is not, or the path leaves [top] or names `.git`. */
private fun placed(top: Path, path: String): Path? {
  val names = path.split('/')
  if (names.any { it.isEmpty() || it == "." || it == ".." || it.equals(".git", ignoreCase = true) }) return null
  var at = top
  for (name in names.dropLast(1)) {
    at = at.resolve(name)
    val seen = try { Files.readAttributes(at, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS) } catch (_: IOException) { return null }
    if (!seen.isDirectory) return null
  }
  return at.resolve(names.last())
}

/**
 * Reads [RollBackFacts]. [repository] must be the real top of a checkout, named with no link. Null when it is not,
 * when the path is not that of a file inside it, when the last commit has a folder or a submodule there, or when git
 * did not answer. Runs git: not for the UI thread.
 */
internal fun readRollBack(repository: String, path: String): RollBackFacts? {
  val given = Path.of(repository).toAbsolutePath().normalize()
  val top = try { given.toRealPath() } catch (_: IOException) { return null }
  if (top != given) return null
  return oneGitAtATime(top.toString()) { readIn(top, path) }
}

private fun readIn(top: Path, path: String): RollBackFacts? {
  val dir = top.toString()
  val env = environment(top)
  val file = placed(top, path) ?: return null
  val onDisk = try { stamp(file) } catch (_: IOException) { return null }
  if (onDisk == "folder" || onDisk == "other") return null
  afterStamp?.invoke()
  val shown = showGit(dir, "rev-parse", "--show-toplevel", extraEnvironment = env)
  if (!shown.ok || shown.output.isEmpty()) return null
  val shownTop = try { Path.of(shown.output).toRealPath() } catch (_: IOException) { return null }
  if (shownTop != top) return null
  val head = showGit(dir, "rev-parse", "-q", "--verify", "HEAD^{commit}", extraEnvironment = env)
  // Exit 1 with nothing said: the repository has no commit yet.
  if (head.exit == 1 && head.output.isEmpty()) return RollBackFacts(dir, path, inCommit = false, differs = true, seen = "no commit")
  if (!head.ok) return null
  val commit = head.output
  val tree = showGit(dir, "ls-tree", "-z", commit, "--", path, extraEnvironment = env)
  if (!tree.ok) return null
  val entry = tree.fields().firstOrNull()
  // "<mode> <type> <name>\t<path>": a folder (tree) or a submodule (commit) there would put back more than this file.
  if (entry != null && entry.split(' ').getOrNull(1) != "blob") return null
  val inCommit = entry != null
  val index = showGit(dir, "ls-files", "-s", "-z", "--", path, extraEnvironment = env)
  if (!index.ok) return null
  // Entries below the path ("<mode> <name> <stage>\t<path>") are other files: the command would put them back too.
  if (index.fields().any { it.substringAfter('\t') != path }) return null
  if (!inCommit) return RollBackFacts(dir, path, inCommit = false, differs = true, seen = "not in $commit")
  // Exit 1: the index or the disk differs from the last commit; 0: neither does.
  val staged = showGit(dir, "diff", "--no-ext-diff", "--no-textconv", "--quiet", "--cached", commit, "--", path, extraEnvironment = env)
  val disk = showGit(dir, "diff", "--no-ext-diff", "--no-textconv", "--quiet", commit, "--", path, extraEnvironment = env)
  if (staged.exit !in setOf(0, 1) || disk.exit !in setOf(0, 1)) return null
  val differs = staged.exit == 1 || disk.exit == 1 || index.stdout.isEmpty() || onDisk == "gone"
  // A write while git read: the answers may be about another text than the one seen. The file and its entry are looked at last again.
  val indexAfter = showGit(dir, "ls-files", "-s", "-z", "--", path, extraEnvironment = env)
  if (!indexAfter.ok || !indexAfter.stdout.contentEquals(index.stdout)) return null
  if ((try { stamp(file) } catch (_: IOException) { return null }) != onDisk) return null
  return RollBackFacts(dir, path, inCommit = true, differs = differs, seen = "$commit\n${index.stdout.decodeToString()}\n$onDisk")
}

/** A seam for tests: runs right after the file was first looked at in a read. */
@Volatile
internal var afterStamp: (() -> Unit)? = null

/** The commit that [facts] saw; null for none. */
private fun commitOf(facts: RollBackFacts): String? = facts.seen.lineSequence().first().takeIf { it.length >= 40 && it.all { c -> c.isLetterOrDigit() } }

/**
 * Puts the file of [facts] back to the commit that the question was about, in the index and on the disk, when the
 * repository, that commit, the entry of the index and the file are still what the question saw. Null when done,
 * else the reason. The look and the command run in one turn of the repository, so no other git command of j3 comes
 * between them. `git restore` runs no hook. Runs git: not for the UI thread.
 */
internal fun rollBack(facts: RollBackFacts): String? {
  val name = facts.path.substringAfterLast('/')
  if (!facts.inCommit) return ROLL_BACK_NOT_IN_GIT
  if (!facts.differs) return ROLL_BACK_SAME
  val commit = commitOf(facts) ?: return "j3 could not tell the last commit of $name: nothing was done."
  val given = Path.of(facts.repository)
  val top = try { given.toRealPath() } catch (_: IOException) { return "The repository of $name is gone: nothing was done." }
  if (top != given) return "The repository of $name is not where it was: nothing was done."
  return oneGitAtATime(top.toString()) {
    val now = readIn(top, facts.path) ?: return@oneGitAtATime "$name is not what it was in Git: nothing was done."
    if (now.seen != facts.seen) return@oneGitAtATime "$name changed while the question was open: nothing was done."
    val run = runGit(
      top.toString(), "restore", "--source=$commit", "--staged", "--worktree", "--", facts.path, extraEnvironment = environment(top), gentleStopMs = 3_000,
    )
    if (run.ok) null else run.reason()
  }
}
