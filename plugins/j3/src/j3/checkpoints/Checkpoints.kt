package j3.checkpoints

import j3.J3Paths
import j3.git.GitRun
import j3.git.GitUnavailable
import j3.git.oneGitAtATime
import j3.git.runGit
import j3.worktrees.WorktreeManager
import java.io.IOException
import java.io.InputStream
import java.nio.file.DirectoryStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFileAttributes
import java.nio.file.attribute.PosixFilePermission
import java.util.UUID
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/** One snapshot of a thread's folder: the ref `refs/j3/<thread>/<index>` and the commit it names. */
data class Checkpoint(val index: Int, val commit: String, val label: String, val takenAt: Long)

/**
 * What a restore did. [restored] files were written and [deleted] files removed. [safety] is the snapshot of the folder
 * as it was before. [skipped] paths were left as they are: a file git ignores lies there, or a repository of its
 * own; a link there cannot be made, or something lies in the place of such a link; or a snapshot has the path and
 * another path that is the same entry on this disk; or the folder it lies in stays as it is, because a path of the
 * snapshot in that folder is not made and no other is.
 * [problem] says why the restore stopped before its end; null when it did not. [unnamed] files were left as they
 * are too: their names are not valid UTF-8, and no snapshot of j3 has them.
 */
data class RestoreResult(
  val restored: Int, val deleted: Int, val safety: Checkpoint, val skipped: List<String> = emptyList(), val problem: String? = null, val unnamed: Int = 0,
)

/** What a snapshot says about [count] files that it does not have because j3 cannot show their names. */
fun notInSnapshot(count: Int): String =
  if (count == 1) "1 file with a name j3 cannot show is not in this snapshot." else "$count files with names j3 cannot show are not in this snapshot."

/** The bytes of a name that is no text, as a key: each byte one character. */
private fun nameKey(name: ByteArray) = String(name, Charsets.ISO_8859_1)

/** A snapshot that was asked for, or why there is none. */
sealed interface TakeResult {
  class Done(val taken: Checkpoints.Taken) : TakeResult

  /** The folder has no snapshots: it is not the top of a checkout, or it is the home folder or one above it. */
  data object Unavailable : TakeResult
  data object TimedOut : TakeResult
  data object Failed : TakeResult
}

/** What differs between two snapshots, or why that is not known. An empty [Done] means that nothing does. */
sealed interface ComparisonResult {
  data class Done(val paths: List<String>) : ComparisonResult
  data object Unavailable : ComparisonResult
  data object TimedOut : ComparisonResult
  data object Failed : ComparisonResult
}

/** Where a folder stands in git: the ref of its [branch], null when none is checked out, and its [commit], null when there is none yet. */
data class HeadSeen(val branch: String?, val commit: String?)

/** A file as a snapshot has it, for showing. */
sealed interface SnapshotText {
  data class Text(val text: String) : SnapshotText

  /** The snapshot has no file there. */
  data object Missing : SnapshotText

  /** There is something that cannot be shown as text: binary, too large, a link, or git could not read it. */
  data object Unreadable : SnapshotText
}

/**
 * Snapshots of the folder [workDir] of the thread [threadId], kept as commits under `refs/j3/<threadId>/`.
 *
 * A snapshot changes nothing the user sees in the repository. The tree is built in an index of j3's own, a file
 * under [tmp] that is removed afterwards. The repository's index, `HEAD`, branches, stash and files are not written.
 * Files that git ignores are in no snapshot. Neither is a repository inside the folder. Neither is a file whose
 * name is not valid UTF-8: j3 cannot open a file by such a name. A snapshot says how many those are ([Taken.unnamed]),
 * and a restore neither writes nor removes one.
 *
 * A snapshot holds each file as the bytes on disk, and a restore writes those bytes back. j3 hashes and writes the
 * files itself: git converts nothing. So no filter (Git LFS is one), line-end rule, encoding or keyword of the
 * repository's attributes applies, and no program they name is started. Hooks and the file-system monitor are
 * switched off for every command.
 *
 * Every command names the repository it is for: none looks for one in the folders above.
 *
 * Every function runs git and waits for it: call none of them on the UI thread. A folder that is not the top of a
 * checkout has no snapshots.
 */
class Checkpoints(
  private val threadId: String, private val workDir: Path, private val tmp: Path = J3Paths.home().resolve("tmp"),
  private val worktrees: WorktreeManager = WorktreeManager(),
  /** The most snapshots the thread has at any time. */
  private val ceiling: Int = MAX_CHECKPOINTS_AT_ALL,
  /** The home folder: a folder at it, or above it, has no snapshots ([j3.projects.broadFolder]). */
  private val userHome: String = j3.userHome(),
) {
  private val dir = workDir.toString()

  /** Every path of a restore is of this file system: a folder opened through the app's own cannot be held open. */
  private val files = jdkFileSystem()
  private val refs = "refs/j3/$threadId/"

  /** A seam for tests: runs after the folder was found to be a checkout and the settings for its commands are made, before the first command of an operation. */
  internal var afterCheck: (() -> Unit)? = null

  /** A seam for tests: runs in a snapshot after the files were looked at and before git reads them. */
  internal var beforeHash: (() -> Unit)? = null

  /** A seam for tests: runs in a restore after a path was checked and just before the file there is removed or made anew. */
  internal var beforeChange: (() -> Unit)? = null

  /** A seam for tests: runs in a restore after the folder for a new folder or link was opened and before that folder or link is made. */
  internal var beforeMake: (() -> Unit)? = null

  /** A seam for tests: the restore works as it does when j3's own folder and the thread's folder lie on two volumes. */
  internal var otherVolume = false

  /** A seam for tests: runs in a restore at the last moment before a folder or link is made, after every check. */
  internal var lastMoment: (() -> Unit)? = null

  /** A seam for tests: runs in a restore before a folder is asked whether it is empty. */
  internal var beforeListing: (() -> Unit)? = null

  /** A seam for tests: runs in a restore before git is asked for the bytes of the files to write. */
  internal var beforeBytes: (() -> Unit)? = null

  /** A seam for tests: runs in a restore after the last change, before the folders it held open are closed. */
  internal var afterChanges: (() -> Unit)? = null

  /** A seam for tests: runs in a restore after a folder below the thread's folder was closed. What it throws is a close that failed. */
  internal var afterClose: (() -> Unit)? = null

  /** A seam for tests: the restore makes folders and links as it does on a system without [NativeFolders]. */
  internal var onlyJdk = false

  /** A seam for tests: names and modes count as they do on Windows. */
  internal var windows = j3.agents.ON_WINDOWS

  /** A seam for tests: whether a link can be made, asked with a folder of j3's own. Windows lets only some users make one. */
  internal var makesLinks: (Path) -> Boolean = { !j3.agents.ON_WINDOWS || canMakeLink(it) }

  /** A seam for tests: the folder counts as one on a disk that holds a file of any name. git is not asked which of the files it names are gone. */
  internal var holdsEveryName = false

  /** A snapshot as it was just taken. [unnamed] files of the folder are not in it: their names are not valid UTF-8. */
  class Taken internal constructor(val snapshot: Checkpoint, internal val names: Set<String>) {
    val unnamed: Int get() = names.size
  }

  /** The id of a tree of the folder, and the names of the files that are not in it because they are no text. */
  private class Tree(val id: String, val unnamed: Set<String>)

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
  fun snapshot(label: String): Checkpoint? = take(label)?.snapshot

  /** As [snapshot], with what the snapshot does not have. */
  fun take(label: String): Taken? = guarded(null) { snapshot(it, label) }

  /** As [take], saying why there is none. */
  fun tryTake(label: String): TakeResult = guarded<TakeResult>(TakeResult.Unavailable) { settings -> snapshot(settings, label)?.let { TakeResult.Done(it) } ?: TakeResult.Failed }

  /**
   * The paths that differ between two snapshots, or why that is not known: git failed, took more than [timeoutSeconds], or named more than
   * [maxBytes] of paths. A file of [from] that is still on the disk was only taken out of git's sight, and does not count. Neither does one
   * whose name is not valid UTF-8, which no snapshot has.
   */
  fun compare(from: Checkpoint, to: Checkpoint, timeoutSeconds: Long = COMPARE_SECONDS, maxBytes: Int = COMPARE_MAX_BYTES): ComparisonResult = guarded<ComparisonResult>(ComparisonResult.Unavailable) { settings ->
    if (from.commit == to.commit) return@guarded ComparisonResult.Done(emptyList())
    val began = System.nanoTime()
    val run = git(settings, "diff-tree", "-r", "-z", "--no-renames", "--no-ext-diff", "--name-status", from.commit, to.commit, maxOutputBytes = maxBytes, timeoutSeconds = timeoutSeconds)
    if (!run.ok) return@guarded if (System.nanoTime() - began >= timeoutSeconds * 1_000_000_000) ComparisonResult.TimedOut else ComparisonResult.Failed
    val fields = run.rawFields()
    if (fields.size % 2 != 0) return@guarded ComparisonResult.Failed
    ComparisonResult.Done(fields.chunked(2).mapNotNull { (status, name) ->
      val path = j3.git.textOrNull(name) ?: return@mapNotNull null
      // A folder in the place of the file is not the file.
      path.takeUnless { status.decodeToString() == "D" && fileThere(path) }
    })
  }

  /** Whether something that is no folder lies at [path] of the folder; false for a path this system does not have. */
  private fun fileThere(path: String): Boolean = try {
    workDir.resolve(path).let { Files.exists(it, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }
  }
  catch (_: java.nio.file.InvalidPathException) {
    false
  }

  /** The commit and the branch that the folder is at; null when they could not be read. */
  fun head(): HeadSeen? = guarded(null) { settings ->
    val branch = git(settings, "symbolic-ref", "--quiet", "HEAD", timeoutSeconds = COMPARE_SECONDS)
    // It answers 1 when no branch is checked out. Anything else that is no answer is a failure.
    if (!branch.ok && branch.exit != 1) return@guarded null
    val commit = git(settings, "rev-parse", "--verify", "--quiet", "HEAD^{commit}", timeoutSeconds = COMPARE_SECONDS)
    if (!commit.ok && commit.exit != 1) return@guarded null
    HeadSeen(branch.output.takeIf { branch.ok }, commit.output.takeIf { commit.ok })
  }

  /** [protect] is the number of a snapshot that stays although it is the oldest: the one a restore is about to use. */
  private fun snapshot(settings: Map<String, String>, label: String, protect: Int? = null): Taken? {
    val now = writeTree(settings) ?: return null
    val tree = now.id
    val newest = list(settings).lastOrNull()
    if (newest != null && treeOf(settings, newest.commit) == tree) return Taken(newest, now.unnamed)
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
    // Never more than the ceiling, whoever makes the snapshots and however often: the oldest go.
    val all = list(settings)
    for (old in all.dropLast(1).filter { it.index != protect }.take((all.size - ceiling).coerceAtLeast(0))) deleteRef(settings, old, "$refs${old.index}", old.commit)
    return Taken(Checkpoint(index, commit, subject, seconds * 1000), now.unnamed)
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

  /** The paths that differ between two snapshots, without the ones whose names are not valid UTF-8. Empty when git cannot say. */
  fun changedPaths(from: Checkpoint, to: Checkpoint): List<String> = guarded(emptyList()) { settings ->
    // A name that is no text names no file that j3 can show or put back.
    git(settings, "diff-tree", "-r", "-z", "--no-renames", "--no-ext-diff", "--name-only", from.commit, to.commit).takeIf { it.ok }
      ?.rawFields()?.mapNotNull { j3.git.textOrNull(it) } ?: emptyList()
  }

  /** The file [path] as [snapshot] has it, when it is text of at most [maxBytes]. */
  fun text(snapshot: Checkpoint, path: String, maxBytes: Long = 1_000_000): SnapshotText = guarded(SnapshotText.Unreadable) { settings ->
    if (!OBJECT_ID.matches(snapshot.commit)) return@guarded SnapshotText.Unreadable
    // The path is taken as it is written, not as a pattern.
    val listed = git(settings + ("GIT_LITERAL_PATHSPECS" to "1"), "ls-tree", "-z", snapshot.commit, "--", path)
    if (!listed.ok) return@guarded SnapshotText.Unreadable
    val entry = listed.stdout.decodeToString().substringBefore('\u0000')
    if (entry.isEmpty()) return@guarded SnapshotText.Missing
    // `<mode> <type> <object>`, a tab, the path.
    val fields = entry.substringBefore('\t').split(' ')
    if (fields.size != 3 || entry.substringAfter('\t') != path) return@guarded SnapshotText.Unreadable
    // A folder there is no file there. A link and a repository of its own are not text.
    if (fields[1] == "tree") return@guarded SnapshotText.Missing
    if (fields[1] != "blob" || fields[0] == LINK || !OBJECT_ID.matches(fields[2])) return@guarded SnapshotText.Unreadable
    val size = git(settings, "cat-file", "-s", fields[2]).takeIf { it.ok }?.output?.toLongOrNull() ?: return@guarded SnapshotText.Unreadable
    if (size > maxBytes) return@guarded SnapshotText.Unreadable
    val bytes = git(settings, "cat-file", "blob", fields[2], maxOutputBytes = (size + 1).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()).takeIf { it.ok }?.stdout ?: return@guarded SnapshotText.Unreadable
    if (bytes.size.toLong() != size || bytes.any { it == 0.toByte() }) SnapshotText.Unreadable else SnapshotText.Text(bytes.decodeToString())
  }

  /** Removes every snapshot of the thread. The files they held go when git next tidies up. False when nothing could be looked at. */
  fun deleteAll(): Boolean = guarded(false) { settings ->
    for (checkpoint in list(settings)) deleteRef(settings, checkpoint, "$refs${checkpoint.index}")
    true
  }

  /**
   * Keeps at most [cap] snapshots: the oldest are dropped first, never one whose number is in [keep]. More than
   * [cap] stay when the rest are all in [keep], up to [ceiling]: over that the oldest go, also the ones in [keep].
   * The newest snapshot always stays.
   */
  fun prune(keep: Set<Int>, cap: Int = MAX_CHECKPOINTS, ceiling: Int = MAX_CHECKPOINTS_AT_ALL) {
    guarded(Unit) { settings ->
      val all = list(settings)
      // The newest is never dropped: the next snapshot is numbered after it and compared with it.
      val older = all.dropLast(1)
      val dropped = older.filter { it.index !in keep }.take((all.size - cap).coerceAtLeast(0)).toMutableList()
      val over = all.size - dropped.size - ceiling
      if (over > 0) dropped += older.filter { it !in dropped }.take(over)
      for (checkpoint in dropped) deleteRef(settings, checkpoint, "$refs${checkpoint.index}", checkpoint.commit)
    }
  }

  private fun deleteRef(settings: Map<String, String>, checkpoint: Checkpoint, vararg args: String) {
    val deleted = git(settings, "update-ref", "-d", *args)
    if (!deleted.ok) LOG.warn("j3: snapshot ${checkpoint.index} of thread $threadId was not removed: ${deleted.reason()}")
  }

  /**
   * Puts the files of the folder back to how [target] has them. First a snapshot of the folder as it is now is
   * taken ("before restore") and handed to [onSafety]: restoring that one undoes this. Only then is a file written.
   *
   * A file is written or deleted only when the two snapshots differ in it. So a file that git ignores is not
   * touched. Where such a file lies in the way of a file of [target], it stays and the path is in
   * [RestoreResult.skipped]. Nothing at or below a repository inside the folder is touched. Every path is checked
   * to lie inside the folder. The thread's folder is opened once, checked to be the folder the restore began with,
   * and kept. A file's folder is opened from there down without following a link: a file is removed and written
   * through that opened folder. A link is put back as a link. A file is removed and
   * made anew, never written through: what else has the same bytes under another name keeps them. The bytes come
   * from `git cat-file` and are written as they are. The repository's index and `HEAD` are not written.
   * A file whose name is not valid UTF-8 is neither written nor removed, whatever [target] has at that name.
   *
   * A snapshot whose tree holds what j3 never records is refused whole, before any change: a repository of its own,
   * a path with a `.git`, `.` or `..` in it, a folder with nothing in it, or an entry that is no file, program or
   * link. Something else wrote that ref.
   *
   * What a restore leaves is settled before the first change. A link that cannot be made is read from the snapshot
   * first, and nothing in its place is removed for it. Two paths of the snapshots that are one entry on this disk
   * (`A` and `a`) in one snapshot are both left: a change at one would be a change at the other. So are a file
   * and a path inside it. A file that has another case in [target] than in the folder is given that name back.
   * A file that would make way for a folder stays when a path in that folder is not made, and then nothing of that
   * folder is made. Where a path of [target] in a folder is not made and no other path in that folder is made, the
   * folder stays as it is: nothing in it is removed. Where some are made and some are not, the folder is not removed
   * when it is empty.
   *
   * Null when nothing was done: [target] is not a snapshot of this thread, or the folder could not be snapshotted.
   * Once the snapshot of the folder as it is was taken, a restore has a result whatever fails: [RestoreResult.problem]
   * says what, and [RestoreResult.safety] is that snapshot. The caller makes sure that no turn runs.
   */
  fun restore(target: Checkpoint, onSafety: (Checkpoint) -> Unit = {}): RestoreResult? = guarded(null) { settings ->
    // The folder as git was told it, and what tells it from another folder that lies at its path later.
    val root = files.getPath(settings.getValue("GIT_WORK_TREE"))
    val rootKey = folderKey(root) ?: return@guarded null
    if (list(settings).none { it == target }) return@guarded null
    val taken = snapshot(settings, "before restore", protect = target.index) ?: return@guarded null
    // What the caller fails with there is the caller's: it passes through, and no file is changed.
    onSafety(taken.snapshot)
    // From here on a restore always has a result, whatever fails: the result names the snapshot of the folder as it was.
    try {
      putBack(settings, root, rootKey, taken, target)
    }
    catch (e: Exception) {
      RestoreResult(0, 0, taken.snapshot, problem = stopped(e), unnamed = taken.unnamed)
    }
  }

  /** Why a restore ended at [e], for the user. An interruption stays one for the thread. */
  private fun stopped(e: Exception): String {
    if (e is InterruptedException) Thread.currentThread().interrupt()
    // These two only carry the failure of a listing.
    val cause = if (e is java.nio.file.DirectoryIteratorException || e is java.io.UncheckedIOException) e.cause ?: e else e
    return (cause.message ?: cause.javaClass.simpleName).trimEnd('.') + "."
  }

  /** The restore itself, after the snapshot [taken] of the folder as it is. */
  private fun putBack(settings: Map<String, String>, root: Path, rootKey: Any, taken: Taken, target: Checkpoint): RestoreResult {
    val safety = taken.snapshot
    val own = try {
      madeByJ3(settings, target)
    }
    catch (e: IOException) {
      return RestoreResult(0, 0, safety, problem = (e.message ?: e.javaClass.simpleName).trimEnd('.') + ".")
    }
    if (!own) return RestoreResult(0, 0, safety, problem = NOT_OF_J3)
    val raw = git(settings, "diff-tree", "-r", "-z", "--no-renames", "--no-ext-diff", safety.commit, target.commit, maxOutputBytes = MAX_LIST_BYTES)
    if (!raw.ok) return RestoreResult(0, 0, safety, problem = raw.reason())
    val skipped = ArrayList<String>()
    val deletions = ArrayList<Pair<String, Path>>()
    val writes = ArrayList<Write>()
    // The files that stay as they are because their names are no text: the ones of the folder, and the ones [target] names.
    val unnamed = HashSet(taken.names)
    val fields = raw.rawFields()
    val changes = ArrayList<Pair<List<String>, String>>()
    // The folders, as far as their names are text, of the files of [target] that are not made because their names are no text.
    val aboveUnnamed = LinkedHashSet<String>()
    for (n in 0 until fields.size - 1 step 2) {
      // ":<mode before> <mode after> <id before> <id after> <status>", then the path.
      val facts = fields[n].decodeToString().removePrefix(":").split(' ')
      if (facts.size < 5) return RestoreResult(0, 0, safety, problem = "git listed the changes in a form j3 does not know.", unnamed = unnamed.size)
      val path = j3.git.textOrNull(fields[n + 1])
      // As text the name would be the name of another file: nothing is written or removed there.
      if (path == null) {
        unnamed += nameKey(fields[n + 1])
        if (facts[4] != "D") textFolder(fields[n + 1])?.let { aboveUnnamed += it }
      }
      // Windows has no mode for a program. An earlier snapshot can have one: the file is as it was all the same.
      else if (windows && facts[0] in PLAIN && facts[1] in PLAIN && facts[2] == facts[3]) continue
      else changes += facts to path
    }
    // A repository inside the folder, in either snapshot: nothing at it or below it is touched.
    val nested = changes.filter { (facts, _) -> facts.take(2).any { it == GITLINK } }.map { it.second }
    val repositories = HashMap<Path, Boolean>()
    // What the changes came to, once they are over: a failure after them does not take it away.
    var changed: RestoreResult? = null
    val done = try {
      withScratch { scratch ->
        // What stays as it is, is settled before the first change: nothing is removed to make way for what is then not made.
        val entries = SameEntries(root)
        val left = LinkedHashSet<String>()
        val leftKeys = HashSet<String>()
        try {
          for ((key, paths) in sameOnDisk(settings, entries, safety, target, changes)) {
            leftKeys += key
            left += paths
          }
          for (path in linksNotMade(settings, scratch, changes)) {
            leftKeys += entries.key(path)
            left += path
          }
        }
        catch (e: IOException) {
          return@withScratch RestoreResult(0, 0, safety, problem = (e.message ?: e.javaClass.simpleName).trimEnd('.') + ".")
        }
        skipped += left
        // The keys of the entries that a path of [target] which is not made lies in.
        val aboveNotMade = HashSet<String>()
        for (folder in aboveUnnamed) if (inside(root, folder) != null) {
          aboveNotMade += entries.keysAbove(folder)
          aboveNotMade += entries.key(folder)
        }
        for ((facts, path) in changes) {
          val file = inside(root, path)
          val before = deletions.size + writes.size
          when {
            // A path that stays, and everything in it: neither removed nor written.
            entries.within(path, leftKeys) -> if (path !in left) skipped += path
            // A repository inside the folder is not j3's to change, and a path that leaves the folder is nobody's.
            file == null || facts[0] == GITLINK || facts[1] == GITLINK || nested.any { path.startsWith("$it/") } || insideNested(root, file, repositories) -> skipped += path
            facts[4] == "D" -> deletions += path to file
            facts[1] != FILE && facts[1] != PROGRAM && facts[1] != LINK || !OBJECT_ID.matches(facts[3]) -> skipped += path
            else -> writes += Write(path, file, facts[1], facts[3], facts[4] == "A")
          }
          if (file != null && facts[4] != "D" && before == deletions.size + writes.size) aboveNotMade += entries.keysAbove(path)
        }
        // A file is removed to make way for a folder. Where a path in that folder is not made, the file stays, and
        // nothing else is made in its place: a folder is not half made.
        val stays = deletions.mapNotNullTo(HashSet()) { (path, _) -> entries.key(path).takeIf { it in aboveNotMade } }
        if (stays.isNotEmpty()) {
          deletions.removeAll { (path, _) -> entries.within(path, stays).also { if (it) skipped += path } }
          writes.removeAll { write -> entries.within(write.path, stays).also { if (it) skipped += write.path } }
        }
        // A folder in which a path is not made, and no other is: it stays as it is. Nothing in it is removed.
        val made = writes.flatMapTo(HashSet()) { entries.keysAbove(it.path) }
        val untouched = aboveNotMade.filterTo(HashSet()) { it !in made }
        deletions.removeAll { (path, _) -> entries.within(path, untouched).also { if (it) skipped += path } }
        // Any other folder in which a path is not made is never removed, also when it is empty on the way.
        val keeps = Keeps(entries, aboveNotMade)
        val top = openRoot(root, rootKey) ?: return@withScratch RestoreResult(0, 0, safety, problem = "the folder is not the folder it was when the restore began, and no file was changed")
        top.use {
          val native = try {
            if (onlyJdk) null else NativeFolders.open(root, rootKey)
          }
          catch (_: IOException) {
            return@withScratch RestoreResult(0, 0, safety, problem = "the folder is not the folder it was when the restore began, and no file was changed")
          }
          try {
            secure(j3.disk.openFolder(scratch)).use { own ->
              val did = change(settings, Hands(root, top, scratch, own, otherVolume, native, keeps), safety, deletions, writes, skipped)
              changed = did
              afterChanges?.invoke()
              did
            }
          }
          finally {
            native?.close()
          }
        }
      }
    }
    catch (e: Exception) {
      val did = changed ?: throw e
      did.copy(problem = did.problem ?: stopped(e))
    }
    return done.copy(unnamed = unnamed.size)
  }

  /**
   * Whether the tree of [target] holds only what a snapshot of j3 records ([treeOfNow]): files, programs and links,
   * at paths that stay inside the folder and outside every `.git`, and no folder with nothing in it. Another tree
   * is of a ref that something else wrote. A name that is text is checked as [inside] checks it. Fails when git
   * cannot list the tree.
   */
  private fun madeByJ3(settings: Map<String, String>, target: Checkpoint): Boolean {
    val listed = git(settings, "ls-tree", "-r", "-t", "-z", target.commit, maxOutputBytes = MAX_LIST_BYTES, timeoutSeconds = SLOW_GIT_SECONDS)
    if (!listed.ok) throw IOException(listed.reason())
    // The folder that was listed last, with the `/` after it: the next entry lies in it, or the folder is empty.
    var folder: ByteArray? = null
    for (field in listed.rawFields()) {
      // `<mode> <type> <object>`, a tab, the path.
      val tab = field.indexOf('\t'.code.toByte())
      if (tab < 0) return false
      val facts = String(field, 0, tab, Charsets.ISO_8859_1).split(' ')
      val raw = field.copyOfRange(tab + 1, field.size)
      val open = folder
      if (open != null && !(raw.size > open.size && open.indices.all { raw[it] == open[it] })) return false
      // A name that is no text is bytes: each byte is one character then.
      if (!plainNames((j3.git.textOrNull(raw) ?: nameKey(raw)).split('/'))) return false
      val isFolder = facts.getOrNull(1) == "tree"
      if (!isFolder && facts[0] != FILE && facts[0] != PROGRAM && facts[0] != LINK) return false
      folder = if (isFolder) raw + '/'.code.toByte() else null
    }
    return folder == null
  }

  /** Whether the [names] of a path are all names of files or folders of the thread: none is empty, `.`, `..` or a `.git`. */
  private fun plainNames(names: List<String>): Boolean = names.none { it.isEmpty() || it == "." || it == ".." || j3.disk.isGitName(it, windows) }

  /**
   * The entries that a snapshot of a restore cannot have on this disk as it names them, where the restore would
   * change the entry or something in it: by key, each with its paths ([SameEntries.conflicts]). The snapshot names
   * two paths that are one entry here, or a file and a path inside it. Removing or writing one of them would remove
   * or write the other. Fails when git cannot list a snapshot.
   */
  private fun sameOnDisk(
    settings: Map<String, String>, entries: SameEntries, safety: Checkpoint, target: Checkpoint, changes: List<Pair<List<String>, String>>,
  ): Map<String, List<String>> {
    val found = LinkedHashMap<String, List<String>>()
    for (commit in listOf(safety.commit, target.commit)) {
      val listed = git(settings, "ls-tree", "-r", "-z", "--name-only", commit, maxOutputBytes = MAX_LIST_BYTES, timeoutSeconds = SLOW_GIT_SECONDS)
      if (!listed.ok) throw IOException(listed.reason())
      for ((key, paths) in entries.conflicts(listed.rawFields().mapNotNull { j3.git.textOrNull(it) })) found[key] = (found[key].orEmpty() + paths).distinct()
    }
    if (found.isEmpty()) return found
    val touched = HashSet<String>()
    for ((_, path) in changes) found.keys.filterTo(touched) { it !in touched && entries.atOrIn(path, it) }
    return found.filterKeys { it in touched }
  }

  /**
   * The links among [changes] that a restore does not make: the place is not valid UTF-8, so as text it would be
   * another place; or this system cannot name it; or it is longer than a link can be; or this user can make no link.
   * Read from the snapshot before anything is changed. Fails when git does not hand over a link.
   */
  private fun linksNotMade(settings: Map<String, String>, scratch: Path, changes: List<Pair<List<String>, String>>): List<String> {
    val links = changes.filter { (facts, _) -> facts[4] != "D" && facts[1] == LINK && OBJECT_ID.matches(facts[3]) }.map { (facts, path) -> path to facts[3] }
    if (links.isEmpty()) return emptyList()
    if (!makesLinks(scratch)) return links.map { it.first }
    val not = ArrayList<String>()
    val pack = scratch.resolve("links")
    for (part in links.chunked(BLOBS_AT_ONCE)) {
      val asked = git(settings, "cat-file", "--batch", stdin = part.joinToString("") { it.second + "\n" }.toByteArray(), stdoutTo = pack, timeoutSeconds = SLOW_GIT_SECONDS)
      if (!asked.ok) throw IOException(asked.reason())
      Files.newInputStream(pack).buffered().use { input ->
        for ((path, id) in part) {
          val header = readLine(input)
          val size = header.removePrefix("$id blob ").toLongOrNull()
          if (size == null || !header.startsWith("$id blob ")) throw IOException("the snapshot does not have the bytes of $path")
          val place = if (size > MAX_LINK_BYTES) null.also { input.skipNBytes(size) } else j3.git.textOrNull(input.readNBytes(size.toInt()))
          if (input.read() != '\n'.code) throw IOException("git ended the bytes of $path in a form j3 does not know")
          val named = !place.isNullOrEmpty() && try { files.getPath(place); true } catch (_: java.nio.file.InvalidPathException) { false }
          if (!named) not += path
        }
      }
    }
    return not
  }

  /**
   * The thread's folder as a restore holds it: [top] is the folder itself, opened once and kept. New folders and
   * links are made through [native], which holds the same folder. Without it they are made in [scratch], which [own]
   * is, and moved in.
   */
  private class Hands(
    val root: Path, val top: SecureDirectoryStream<Path>, val scratch: Path, val own: SecureDirectoryStream<Path>, var byPath: Boolean, val native: FolderOps?,
    val keeps: Keeps,
  ) {
    var made = 0
  }

  /** The folders that a restore does not remove when they are empty: the entries with the [keys]. */
  private class Keeps(val entries: SameEntries, val keys: Set<String>) {
    fun has(root: Path, folder: Path): Boolean = keys.isNotEmpty() && entries.key(root.relativize(folder).joinToString("/")) in keys
  }

  /** The changes of a restore, all through [hands]. */
  private fun change(
    settings: Map<String, String>, hands: Hands, safety: Checkpoint, deletions: List<Pair<String, Path>>, writes: List<Write>, skipped: MutableList<String>,
  ): RestoreResult {
    val root = hands.root
    var deleted = 0
    var restored = 0
    var problem: String? = null
    // Files are changed from here on. Whatever fails, the restore ends with what it did, and never without a result.
    try {
      for ((path, file) in deletions) {
        try {
          beforeChange?.invoke()
          val gone = inFolder(hands, file.parent, make = false) { folder ->
            val there = kind(folder, file.fileName)
            when {
              there == null -> true
              // A folder where the snapshot of now had a file: it holds something else by now. It stays.
              there.isDirectory -> false
              else -> {
                folder.deleteFile(file.fileName)
                deleted++
                true
              }
            }
          }
          if (gone) removeEmptyFolders(hands, file.parent) else skipped += path
        }
        catch (_: java.nio.file.NoSuchFileException) {
          // The folder it was in is gone, and the file with it.
        }
        catch (_: IOException) {
          skipped += path
        }
      }
      val clear = ArrayList<Write>()
      for (write in writes) {
        val file = write.file
        // Only looked at here. What is in the way is taken away when the file is made, through the folder as it is opened then.
        val free = try {
          when {
            !leadsThroughFolders(root, file) -> false
            // An empty folder where a file goes makes way. One that still holds something holds files git ignores.
            j3.disk.isRealFolder(file) -> Files.list(file).use { it.findAny().isEmpty }
            // The snapshot of the folder as it is does not have this file, and it is there: git ignores it. It stays.
            write.added -> !Files.exists(file, LinkOption.NOFOLLOW_LINKS)
            else -> true
          }
        }
        catch (_: IOException) {
          false
        }
        if (free) clear += write else skipped += write.path
      }
      if (clear.isNotEmpty()) run {
        val pack = hands.scratch.resolve("blobs")
        // A part at a time: what git hands over for one part lies in a file of j3's own until it is written out.
        for (part in clear.chunked(BLOBS_AT_ONCE)) {
          beforeBytes?.invoke()
          val asked = git(settings, "cat-file", "--batch", stdin = part.joinToString("") { it.id + "\n" }.toByteArray(), stdoutTo = pack, timeoutSeconds = SLOW_GIT_SECONDS)
          if (!asked.ok) {
            problem = asked.reason()
            return@run
          }
          try {
            Files.newInputStream(pack).buffered().use { input ->
              for (write in part) {
                val header = readLine(input)
                val size = header.removePrefix("${write.id} blob ").toLongOrNull()
                if (size == null || !header.startsWith("${write.id} blob ")) throw IOException("the snapshot does not have the bytes of ${write.path}")
                // Counted when the file is there: a failure after that does not take it out of the count.
                val made = put(hands, write, input, size) { restored++ }
                if (input.read() != '\n'.code) throw IOException("git ended the bytes of ${write.path} in a form j3 does not know")
                if (!made) skipped += write.path
              }
            }
          }
          catch (e: IOException) {
            problem = (e.message ?: e.javaClass.simpleName).trimEnd('.') + "."
            return@run
          }
          catch (e: java.nio.file.InvalidPathException) {
            problem = "A link of the snapshot names a place this system cannot name (${e.reason})."
            return@run
          }
        }
      }
    }
    catch (e: Exception) {
      problem = stopped(e)
    }
    return RestoreResult(restored, deleted, safety, skipped, problem)
  }

  /** The folders that the path [raw] begins with, as far as their names are text; null when the first name is none or the path has no folder. */
  private fun textFolder(raw: ByteArray): String? {
    val names = ArrayList<String>()
    var from = 0
    for (at in raw.indices) if (raw[at] == '/'.code.toByte()) {
      names += j3.git.textOrNull(raw.copyOfRange(from, at)) ?: break
      from = at + 1
    }
    return names.takeIf { it.isNotEmpty() }?.joinToString("/")
  }

  /** A file of a snapshot to write: its [mode] and the [id] of its bytes. [added] when the folder's own snapshot has no file there. */
  private class Write(val path: String, val file: Path, val mode: String, val id: String, val added: Boolean)

  private fun readLine(input: InputStream): String {
    val line = java.io.ByteArrayOutputStream()
    while (true) {
      val byte = input.read()
      if (byte < 0 || byte == '\n'.code) return line.toString(Charsets.UTF_8)
      if (line.size() > 200) throw IOException("git answered in a form j3 does not know")
      line.write(byte)
    }
  }

  /** Whether this user can make a link in [folder]: one is made there and taken away. */
  private fun canMakeLink(folder: Path): Boolean = try {
    val probe = folder.resolve("probe")
    Files.createSymbolicLink(probe, files.getPath("nowhere"))
    Files.delete(probe)
    true
  }
  catch (_: IOException) {
    false
  }

  /** What tells the folder at [folder] from every other folder; null when a link, a file or nothing lies there, or the system cannot tell. */
  private fun folderKey(folder: Path): Any? = try {
    j3.disk.attributesOf(folder, LinkOption.NOFOLLOW_LINKS).takeIf { it.isDirectory }?.fileKey()
  }
  catch (_: IOException) {
    null
  }

  private fun keyOf(opened: SecureDirectoryStream<Path>): Any? = opened.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes().fileKey()

  /** Opens the thread's folder [root]; null when what was opened is not the folder that [key] names: its path leads elsewhere by now. */
  private fun openRoot(root: Path, key: Any): SecureDirectoryStream<Path>? {
    val opened = try { secure(j3.disk.openFolder(root)) } catch (_: IOException) { return null }
    val same = try { keyOf(opened) == key } catch (_: IOException) { false }
    if (!same) opened.close()
    return opened.takeIf { same }
  }

  /**
   * Runs [block] with [folder] of the thread's folder, opened from the kept folder down one folder at a time and never
   * through a link. What [block] does through that opened folder happens in the folder itself, also when its path
   * is given to something else meanwhile. With [make], folders that are missing are made on the way.
   */
  private fun <T> inFolder(hands: Hands, folder: Path, make: Boolean, block: (SecureDirectoryStream<Path>) -> T): T {
    val root = hands.root
    if (!folder.startsWith(root)) throw IOException("$folder does not lie in the folder")
    var opened = hands.top
    try {
      var at = root
      if (folder != root) for (part in root.relativize(folder)) {
        at = at.resolve(part)
        val next = try {
          opened.newDirectoryStream(part, LinkOption.NOFOLLOW_LINKS)
        }
        catch (e: java.nio.file.NoSuchFileException) {
          if (!make) throw e
          make(hands, opened, at, link = null)
          opened.newDirectoryStream(part, LinkOption.NOFOLLOW_LINKS)
        }
        if (opened !== hands.top) opened.close()
        opened = secure(next)
      }
      return block(opened)
    }
    finally {
      if (opened !== hands.top) {
        opened.close()
        afterClose?.invoke()
      }
    }
  }

  /**
   * Makes a folder at [at], which lies in the opened [parent], or the link [link] when one is given.
   *
   * On macOS and Linux the system makes it in a folder that [FolderOps] opened itself from the thread's folder down,
   * after a check that this is the folder [parent] is. No path is used, and what lies at [at] is not replaced.
   *
   * On another system the JDK can make neither in an opened folder. It is made in j3's own folder and moved into
   * [parent] from there. A file that comes to lie at [at] between the last look and the move is replaced by the
   * move. A move does not cross volumes: with j3's own folder on another volume it is made at its path, after a
   * check that the path of [parent] still names the folder that is open. A path that is given to something else
   * between that check and the making is not noticed before the folder or link is made.
   */
  private fun make(hands: Hands, parent: SecureDirectoryStream<Path>, at: Path, link: Path?) {
    beforeMake?.invoke()
    val native = hands.native
    if (native != null) {
      val folders = if (at.parent == hands.root) emptyList() else hands.root.relativize(at.parent).map { it.toString() }
      if (link == null) native.makeFolder(folders, at.fileName.toString(), keyOf(parent), lastMoment)
      else native.makeLink(folders, at.fileName.toString(), link.toString(), keyOf(parent), lastMoment)
      return
    }
    fun create(place: Path) {
      if (link == null) Files.createDirectory(place) else Files.createSymbolicLink(place, link)
    }
    if (!hands.byPath) {
      val name = files.getPath("made-${hands.made++}")
      create(hands.scratch.resolve(name))
      try {
        // A move puts itself in the place of a file that came to lie there. Looked at as late as can be: the JDK has no move that refuses.
        if (kind(parent, at.fileName) != null) throw java.nio.file.FileAlreadyExistsException(at.toString())
        lastMoment?.invoke()
        hands.own.move(name, parent, at.fileName)
        return
      }
      catch (_: java.nio.file.AtomicMoveNotSupportedException) {
        hands.byPath = true
        Files.deleteIfExists(hands.scratch.resolve(name))
      }
    }
    val key = folderKey(at.parent)
    if (key == null || key != keyOf(parent)) throw IOException("${hands.root.relativize(at.parent).toString().ifEmpty { "the folder" }} is not the folder it was")
    lastMoment?.invoke()
    create(at)
  }

  private fun secure(folder: DirectoryStream<Path>): SecureDirectoryStream<Path> = folder as? SecureDirectoryStream<Path> ?: run {
    folder.close()
    throw IOException("this system cannot open a folder without following links")
  }

  /** What lies at [name] in the opened [folder], a link not followed; null when nothing does. */
  private fun kind(folder: SecureDirectoryStream<Path>, name: Path): BasicFileAttributes? = try {
    folder.getFileAttributeView(name, BasicFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS).readAttributes()
  }
  catch (_: java.nio.file.NoSuchFileException) {
    null
  }

  /**
   * Makes the file or link of [write] anew from the next [size] bytes of [input]. What lies there is removed first,
   * not written into: a link is not followed, and another name for the same file keeps its bytes. A file that
   * replaces a file keeps who may read and write it. Everything happens through the file's folder as [inFolder]
   * opens it. A link is made as [make] says. [done] runs when the file or link is complete, before its folder is closed.
   *
   * False, and nothing at the path is changed, for a link that names a place whose bytes are not valid UTF-8: as
   * text they would name another place.
   */
  private fun put(hands: Hands, write: Write, input: InputStream, size: Long, done: () -> Unit): Boolean {
    val file = write.file
    val name = file.fileName
    val place = if (write.mode != LINK) null else {
      if (size > MAX_LINK_BYTES) throw IOException("the link ${write.path} is longer than a link can be")
      files.getPath(j3.git.textOrNull(input.readNBytes(size.toInt())) ?: return false)
    }
    beforeChange?.invoke()
    inFolder(hands, file.parent, make = true) { folder ->
      var permissions: Set<PosixFilePermission>? = null
      val there = kind(folder, name)
      when {
        there == null -> {}
        there.isDirectory -> {
          if (folder.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS).use { it.iterator().hasNext() }) throw IOException("a folder with files in it lies at ${write.path}")
          folder.deleteDirectory(name)
        }
        // It was not there when the folder was looked at: a file that git ignores came to lie here. It stays.
        write.added -> throw IOException("a file came to lie at ${write.path} while the files were put back")
        else -> {
          if (there.isRegularFile) permissions = posix(folder, name)?.readAttributes()?.permissions()
          folder.deleteFile(name)
        }
      }
      if (place != null) {
        make(hands, folder, file, link = place)
        if (kind(folder, name)?.isSymbolicLink != true) throw IOException("${write.path} no longer lies in the folder")
        done()
        return@inFolder
      }
      java.nio.channels.Channels.newOutputStream(folder.newByteChannel(name, setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS))).use { out ->
        val chunk = ByteArray(64 * 1024)
        var left = size
        while (left > 0) {
          val read = input.read(chunk, 0, minOf(chunk.size.toLong(), left).toInt())
          if (read < 0) throw IOException("git gave fewer bytes for ${write.path} than it said")
          out.write(chunk, 0, read)
          left -= read
        }
      }
      val view = posix(folder, name)
      if (view == null) {
        done()
        return@inFolder
      }
      val wanted = HashSet(permissions ?: view.readAttributes().permissions())
      if (write.mode == PROGRAM) {
        wanted += PosixFilePermission.OWNER_EXECUTE
        if (PosixFilePermission.GROUP_READ in wanted) wanted += PosixFilePermission.GROUP_EXECUTE
        if (PosixFilePermission.OTHERS_READ in wanted) wanted += PosixFilePermission.OTHERS_EXECUTE
      }
      else wanted -= setOf(PosixFilePermission.OWNER_EXECUTE, PosixFilePermission.GROUP_EXECUTE, PosixFilePermission.OTHERS_EXECUTE)
      view.setPermissions(wanted)
      done()
    }
    return true
  }

  private fun posix(folder: SecureDirectoryStream<Path>, name: Path): PosixFileAttributeView? = try {
    folder.getFileAttributeView(name, PosixFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS)
  }
  catch (_: UnsupportedOperationException) {
    null
  }

  /** [path] of a snapshot as a file inside [root]; null when it is not a plain path that stays inside the folder. */
  private fun inside(root: Path, path: String): Path? {
    val names = path.split('/')
    // A name that Windows cannot hold leads to another file there, or to a device.
    if (!plainNames(names) || windows && names.any { j3.disk.windowsNameProblem(it) != null }) return null
    val file = try { root.resolve(path).normalize() } catch (_: java.nio.file.InvalidPathException) { return null }
    return file.takeIf { it.startsWith(root) && it != root }
  }

  /** Whether a folder between [root] and [file] is a repository of its own: it has a `.git`. [known] keeps what was found for a folder. */
  private fun insideNested(root: Path, file: Path, known: MutableMap<Path, Boolean> = HashMap()): Boolean {
    val folder = file.parent
    if (folder == null || folder == root || !folder.startsWith(root)) return false
    return known.getOrPut(folder) { Files.exists(folder.resolve(".git"), LinkOption.NOFOLLOW_LINKS) || insideNested(root, folder, known) }
  }

  /** Whether every folder between [root] and [file] that exists is a real folder: not a link, which leads elsewhere, and not a file. */
  private fun leadsThroughFolders(root: Path, file: Path): Boolean {
    var folder = file.parent
    while (folder != null && folder != root) {
      if (!folder.startsWith(root)) return false
      if (Files.exists(folder, LinkOption.NOFOLLOW_LINKS) && !j3.disk.isRealFolder(folder)) return false
      folder = folder.parent
    }
    return folder == root
  }

  /**
   * Removes [folder] and the folders above it, below [root], for as long as they are empty. Each through its opened
   * parent. A folder that the restore keeps ([Hands.keeps]) ends it.
   */
  private fun removeEmptyFolders(hands: Hands, folder: Path?) {
    val root = hands.root
    var current = folder
    while (current != null && current != root && current.startsWith(root) && !hands.keeps.has(root, current)) {
      val name = current.fileName
      val gone = try {
        inFolder(hands, current.parent, make = false) { parent ->
          val empty = parent.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS).use {
            beforeListing?.invoke()
            !it.iterator().hasNext()
          }
          if (empty) parent.deleteDirectory(name)
          empty
        }
      }
      catch (_: IOException) {
        false
      }
      if (!gone) return
      current = current.parent
    }
  }

  /** The tree of [commit]; null when git cannot say. */
  private fun treeOf(settings: Map<String, String>, commit: String): String? = git(settings, "rev-parse", "--verify", "--quiet", "$commit^{tree}").takeIf { it.ok }?.output

  /**
   * Writes the folder as it is now into the repository as a tree and returns its id. Null when git failed.
   *
   * git only names the files: the ones it tracks and the ones it neither tracks nor ignores. j3 looks at each one
   * itself. A file goes in as its bytes on disk (`hash-object --no-filters`), a link as the place it names, and a
   * program stays a program. What is not there, a folder (a repository of its own) and anything else are left out.
   * A file whose name is not valid UTF-8 is left out and counted: j3 cannot look at it by that name.
   * The tree is put together in an index of j3's own.
   */
  private fun writeTree(settings: Map<String, String>): Tree? {
    // A file that goes away while it is being read fails the whole reading: once more, then.
    repeat(2) { treeOfNow(settings)?.let { return it } }
    return null
  }

  private fun treeOfNow(settings: Map<String, String>): Tree? = withScratch { scratch ->
    val listed = git(settings, "ls-files", "-z", "--cached", "--others", "--exclude-standard", maxOutputBytes = MAX_LIST_BYTES, timeoutSeconds = SLOW_GIT_SECONDS)
    if (!listed.ok) return@withScratch null
    val root = workDir.toRealPath()
    val repositories = HashMap<Path, Boolean>()
    val entries = ArrayList<Entry>()
    var links = 0
    // A name is bytes. One that is no text is not made into text: that would be the name of no file, or of another one.
    val unnamed = HashSet<String>()
    val paths = java.util.TreeSet<String>()
    for (name in listed.rawFields()) {
      val path = j3.git.textOrNull(name)
      if (path == null) unnamed += nameKey(name) else paths += path
    }
    if (unnamed.isNotEmpty() && !holdsEveryName) {
      // git names a file it tracks also when the file is not there. Such a file is missing from no snapshot.
      val gone = git(settings, "ls-files", "-z", "--deleted", maxOutputBytes = MAX_LIST_BYTES, timeoutSeconds = SLOW_GIT_SECONDS)
      if (!gone.ok) return@withScratch null
      for (name in gone.rawFields()) unnamed -= nameKey(name)
    }
    for (path in paths) {
      val file = inside(root, path) ?: continue
      if (insideNested(root, file, repositories) || !leadsThroughFolders(root, file)) continue
      try {
        val attributes = j3.disk.attributesOf(file, LinkOption.NOFOLLOW_LINKS)
        when {
          attributes.isSymbolicLink -> {
            // The place the link names, kept in a file of j3's own for git to hash: the link is never followed.
            val place = Files.readSymbolicLink(file).toString()
            entries += Entry(path, LINK, Files.writeString(scratch.resolve("link-${links++}"), place).toString(), file, place = place)
          }
          attributes.isRegularFile -> entries += Entry(path, if (!windows && Files.isExecutable(file)) PROGRAM else FILE, file.toString(), file, attributes.fileKey())
        }
      }
      catch (_: java.nio.file.NoSuchFileException) {
        // Deleted: not in the snapshot.
      }
      catch (_: IOException) {
        // It is there and cannot be looked at. A snapshot without it would say it was deleted: no snapshot, then.
        return@withScratch null
      }
    }
    beforeHash?.invoke()
    val index = StringBuilder()
    for (part in entries.chunked(HASHES_AT_ONCE)) {
      val hashed = git(
        settings, "hash-object", "-w", "--no-filters", "--stdin-paths", stdin = part.joinToString("") { j3.git.gitQuoted(it.source) + "\n" }.toByteArray(),
        maxOutputBytes = MAX_LIST_BYTES, timeoutSeconds = SLOW_GIT_SECONDS,
      )
      val ids = if (hashed.ok) hashed.output.lines() else return@withScratch null
      if (ids.size != part.size || ids.any { !OBJECT_ID.matches(it) }) return@withScratch null
      part.forEachIndexed { n, entry -> index.append(entry.mode).append(' ').append(ids[n]).append('\t').append(entry.path).append('\u0000') }
    }
    // git read each file by its path, after j3 looked at it. A file that is another file by now, or a link, may
    // have been read as what it is now: nothing of this reading is used then.
    for (entry in entries) {
      val same = try {
        if (entry.place != null) Files.readSymbolicLink(entry.file).toString() == entry.place
        else j3.disk.attributesOf(entry.file, LinkOption.NOFOLLOW_LINKS).let { it.isRegularFile && it.fileKey() == entry.fileKey }
      }
      catch (_: IOException) {
        false
      }
      if (!same) return@withScratch null
    }
    val own = settings + ("GIT_INDEX_FILE" to scratch.resolve("index").toString())
    if (!git(own, "update-index", "-z", "--index-info", stdin = index.toString().toByteArray(), timeoutSeconds = SLOW_GIT_SECONDS).ok) return@withScratch null
    git(own, "write-tree").takeIf { it.ok }?.output?.takeIf { OBJECT_ID.matches(it) }?.let { Tree(it, unnamed) }
  }

  /** A file of the folder for a snapshot: its [path] in the tree, its [mode], and the file git hashes for it ([source]). */
  private class Entry(
    val path: String, val mode: String, val source: String, val file: Path,
    /** What the file system says the file is, for a file: another file at the same path has another one. */
    val fileKey: Any? = null,
    /** The place a link names; null for a file. */
    val place: String? = null,
  )

  /** Runs [block] with a folder of j3's own, outside the repository, that is removed afterwards: for the index and other files of one operation. */
  @OptIn(ExperimentalPathApi::class)
  private fun <T> withScratch(block: (Path) -> T): T {
    val tmp = files.getPath(tmp.toString())
    Files.createDirectories(tmp)
    val own = Files.createDirectory(tmp.resolve("$LEFTOVER${UUID.randomUUID()}"))
    try {
      return block(own)
    }
    finally {
      try { own.deleteRecursively() } catch (_: Exception) {}
    }
  }

  /**
   * The settings every command of a snapshot runs with, as environment: no hooks and no file-system monitor. No
   * command here converts a file, so no setting about filters is needed, and none is read.
   */
  private fun settings(pinned: Map<String, String>): Map<String, String> {
    val pairs = listOf("core.hooksPath" to "/dev/null", "core.fsmonitor" to "false") +
                // git on Windows reads no path of more than 260 letters without this.
                if (windows) listOf("core.longpaths" to "true") else emptyList()
    val environment = HashMap(pinned)
    environment["GIT_CONFIG_COUNT"] = pairs.size.toString()
    pairs.forEachIndexed { n, (key, value) ->
      environment["GIT_CONFIG_KEY_$n"] = key
      environment["GIT_CONFIG_VALUE_$n"] = value
    }
    return environment
  }

  private fun git(
    environment: Map<String, String>, vararg args: String, stdin: ByteArray? = null, stdoutTo: Path? = null, maxOutputBytes: Int = j3.git.GIT_MAX_OUTPUT_BYTES,
    timeoutSeconds: Long = 60,
  ): GitRun = runGit(dir, *args, extraEnvironment = environment, unset = ELSEWHERE, stdin = stdin, stdoutTo = stdoutTo, maxOutputBytes = maxOutputBytes, timeoutSeconds = timeoutSeconds)

  /**
   * Runs [block] while no other git command of j3 runs in the folder, if the folder can have snapshots. [otherwise]
   * when it cannot, or git is not installed.
   */
  private fun <T> guarded(otherwise: T, block: (settings: Map<String, String>) -> T): T {
    // A folder at or above the home folder, or a whole disk, has no snapshots: a snapshot without its untracked files
    // would make a restore remove them, and one with them would go through all of it.
    if (j3.projects.broadFolder(dir, userHome) != null) return otherwise
    if (!Files.isDirectory(workDir)) return otherwise
    return try {
      oneGitAtATime(dir) {
        val pinned = if (usable()) pinned() else null
        if (pinned == null) otherwise
        else {
          val settings = settings(pinned)
          afterCheck?.invoke()
          block(settings)
        }
      }
    }
    catch (_: GitUnavailable) {
      otherwise
    }
  }

  companion object {
    /** The name of the ref of snapshot [index] of the thread [threadId]; null when the id is not safe in a ref name. */
    fun refOf(threadId: String, index: Int): String? = if (SAFE_ID.matches(threadId) && index >= 0) "refs/j3/$threadId/$index" else null

    /** The limits of a comparison of two snapshots for a review ([compare]). */
    const val COMPARE_SECONDS = 10L
    const val COMPARE_MAX_BYTES = 8 * 1024 * 1024

    /** How many snapshots a thread keeps. */
    const val MAX_CHECKPOINTS = 50
    /** How many snapshots a thread keeps at the very most, also when messages still refer to all of them. */
    const val MAX_CHECKPOINTS_AT_ALL = 200

    /**
     * Removes the folders an operation of j3's left under [tmp] when the app was ended in the middle of it, once
     * they are older than a day at [now]. Nothing else under [tmp] is touched.
     */
    @OptIn(ExperimentalPathApi::class)
    fun sweepLeftovers(tmp: Path = J3Paths.home().resolve("tmp"), now: Long = System.currentTimeMillis()) {
      if (!Files.isDirectory(tmp, LinkOption.NOFOLLOW_LINKS)) return
      val old = try {
        Files.list(tmp).use { all ->
          all.filter { entry ->
            entry.fileName.toString().startsWith(LEFTOVER) && Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS) &&
            try { now - Files.getLastModifiedTime(entry, LinkOption.NOFOLLOW_LINKS).toMillis() > LEFTOVER_AGE_MS } catch (_: IOException) { false }
          }.toList()
        }
      }
      catch (_: IOException) {
        return
      }
      for (entry in old) try { entry.deleteRecursively() } catch (_: Exception) {}
    }

    private val LOG = com.intellij.openapi.diagnostic.Logger.getInstance(Checkpoints::class.java)
    private const val LEFTOVER = "index-"
    private const val LEFTOVER_AGE_MS = 24 * 60 * 60 * 1000L
    private const val FILE = "100644"
    private const val PROGRAM = "100755"

    /** The modes of a file that is no link. */
    private val PLAIN = setOf(FILE, PROGRAM)
    private const val LINK = "120000"
    private const val HASHES_AT_ONCE = 5_000
    private const val BLOBS_AT_ONCE = 200
    /** The longest place a link can name, in bytes: what the system takes, which is less on macOS than elsewhere. */
    private val MAX_LINK_BYTES = if (System.getProperty("os.name").startsWith("Mac", ignoreCase = true)) 1023L else 4095L
    /** The most a list of a folder's files may take: a large checkout has many. */
    private const val MAX_LIST_BYTES = 128 * 1024 * 1024
    /** How long a command that reads every file of the folder may take. */
    private const val SLOW_GIT_SECONDS = 300L
    /** Variables of this process that would send a command's objects, refs or settings to another place than the pinned repository. */
    private val ELSEWHERE = setOf(
      "GIT_COMMON_DIR", "GIT_OBJECT_DIRECTORY", "GIT_ALTERNATE_OBJECT_DIRECTORIES", "GIT_NAMESPACE", "GIT_CONFIG_PARAMETERS", "GIT_CONFIG",
      "GIT_ATTR_SOURCE", "GIT_SHALLOW_FILE", "GIT_GRAFT_FILE", "GIT_REPLACE_REF_BASE", "GIT_PREFIX", "GIT_EXTERNAL_DIFF",
    )
    private const val GITLINK = "160000"
    private const val NOT_OF_J3 = "This snapshot holds entries j3 never records, so nothing was changed."
    private val SAFE_ID = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,99}")
    private val OBJECT_ID = Regex("[0-9a-f]{40,64}")
  }
}
