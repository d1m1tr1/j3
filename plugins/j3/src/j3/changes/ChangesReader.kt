package j3.changes

import j3.git.GitTurn
import j3.git.GitUnavailable
import j3.git.gitTurn
import j3.git.isBranchName
import j3.git.showGit
import j3.threads.TranscriptItem
import j3.threads.visibleItems
import j3.worktrees.WorktreeManager
import j3.checkpoints.Checkpoints
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

/** How git sees a changed file. The reader lists no [RENAMED] file now: it reads with `--no-renames`. */
enum class ChangeKind { ADDED, MODIFIED, DELETED, RENAMED }

/** What the "This turn" list says when the snapshot it is measured from cannot be read. */
const val SNAPSHOT_GONE = "The snapshot from before this turn is gone."

/** What the branch scope says for a base branch whose name j3 does not put on git's command line. */
const val BASE_NOT_NAMED = "The base branch of this thread has a name that j3 does not give to git, so there is nothing to compare with."

/** What a thread's transcript says about the snapshot of its folder taken before its last turn. */
sealed interface TurnSnapshot {
  /** The thread has had no turn, or no snapshot was taken before its last one. */
  data object None : TurnSnapshot

  /** The last turn has just started: its snapshot is not taken yet and may still be. */
  data object Pending : TurnSnapshot

  /** The snapshot with the number [index]. Whether it is still kept is not known here. */
  data class Taken(val index: Int) : TurnSnapshot
}

/**
 * The snapshot taken before the last turn of the transcript [items], as the thread shows it: a turn that was cut away
 * does not count, and a message sent into a running turn started none. [turnRuns] says whether a turn runs now.
 * A session takes the snapshot before it starts the agent. So a running turn without one may still get it for as
 * long as the agent has said nothing, in a thread that had a snapshot before.
 */
fun turnSnapshot(items: List<TranscriptItem>, turnRuns: Boolean): TurnSnapshot {
  val shown = visibleItems(items)
  val at = shown.indexOfLast { j3.ui.chat.startsTurn(it) }
  // A message of another thread's agent keeps no number of a snapshot: an earlier turn's is not its own.
  val message = shown.getOrNull(at) as? TranscriptItem.UserMessage ?: return TurnSnapshot.None
  message.checkpoint?.let { return TurnSnapshot.Taken(it) }
  // What j3 itself writes before the agent starts: notices about the worktree, and the question about the setup scripts.
  // The lines of a background command are j3's own also: a command of an earlier turn can end at any moment.
  val agentSilent = shown.subList(at + 1, shown.size).all {
    it is TranscriptItem.Notice || (it is TranscriptItem.Permission && it.key.startsWith("setup-")) || it is TranscriptItem.Background || it is TranscriptItem.CommandEnded
  }
  // Only a thread that had a snapshot before can get one now: a folder that is no repository never has one.
  val hadOne = shown.subList(0, at).any { it is TranscriptItem.UserMessage && it.checkpoint != null }
  return if (turnRuns && agentSilent && hadOne) TurnSnapshot.Pending else TurnSnapshot.None
}

/**
 * One file a thread changed, measured from the commit the thread started at to the file as it is now.
 * [path] is relative to the thread's folder. [committed] is true when nothing about the file is uncommitted, that is,
 * its whole change is already in commits made since the thread started.
 */
data class FileChange(
  val path: String, val kind: ChangeKind, val added: Int, val removed: Int, val binary: Boolean, val committed: Boolean,
  /** Git does not track the file: no commit that was looked at has it, and the index has not. */
  val untracked: Boolean = false,
)

/** Everything a thread changed, or the reason it cannot be told. [notListed] files were changed too but are left out of a very long list. */
data class ThreadChanges(
  val files: List<FileChange>, val problem: String?, val notListed: Int = 0,
  /** Listed new files that are text, as far as can be told, whose lines could not be counted: too large, or unreadable. */
  val uncounted: Int = 0,
  /** The commit the files were measured from. Null when the changes could not be read. */
  val base: String? = null,
  /** Changed files that are left out of the list: their names are not valid UTF-8, and j3 can neither show nor open them. */
  val unnamed: Int = 0,
  /** The commits of the folder's branch that the branch it is compared with lacks. Only [ChangesReader.readBranch] counts them. Null when they are not counted. */
  val ahead: Int? = null,
  /** The junk files among the changes ([junkLine]), listed or not. */
  val junk: Int = 0,
  /** The lines of a `.gitignore` file that cover those junk files, each once. */
  val junkLines: List<String> = emptyList(),
) {
  val added: Int get() = files.sumOf { it.added }
  val removed: Int get() = files.sumOf { it.removed }
  val uncommittedFiles: Int get() = files.count { !it.committed }
}

/**
 * The lines added and removed in all of [changes]; null when that is not known, or would be short: the changes could
 * not be read, some files are not listed or are left out, or the lines of a file could not be counted.
 */
fun lineTotals(changes: ThreadChanges): Pair<Int, Int>? =
  if (changes.problem != null || changes.notListed > 0 || changes.uncounted > 0 || changes.unnamed > 0) null else changes.added to changes.removed

/** The most that is read of a file of git that names a folder. */
private const val GIT_FILE_BYTES_READ = 4096

/**
 * Whether the repository of the checkout at [folder] has its whole history: it has no file `shallow`, which git
 * keeps beside the objects of a clone that lacks some. Read from the files, with no git command. False when that
 * cannot be told.
 */
internal fun wholeHistory(folder: Path): Boolean = try {
  fun named(file: Path, prefix: String): String? =
    Files.newInputStream(file).use { String(it.readNBytes(GIT_FILE_BYTES_READ), Charsets.UTF_8) }.lineSequence().firstOrNull()?.trim()?.removePrefix(prefix)?.trim()?.takeIf { it.isNotEmpty() }
  val dotGit = folder.resolve(".git")
  // A worktree has a file there that names its own folder inside the repository, and that folder names the repository.
  // Each name is followed as the system follows it, links and all: that is the repository git itself reads.
  val own = if (Files.isDirectory(dotGit)) dotGit.toRealPath() else named(dotGit, "gitdir:")?.let { folder.toRealPath().resolve(it).toRealPath() }
  val common = own?.let { dir -> dir.resolve("commondir").takeIf { Files.isRegularFile(it) }?.let { named(it, "")?.let { name -> dir.resolve(name).toRealPath() } } ?: dir }
  // Only a file that is known not to be there: one that cannot be looked at may be there.
  common != null && Files.isDirectory(common.resolve("objects")) && Files.notExists(common.resolve("shallow"), LinkOption.NOFOLLOW_LINKS)
}
catch (_: Exception) {
  false
}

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
  /** The home folder: a repository at it, or above it, has its untracked files left out ([j3.projects.untrackedFlag]). */
  private val userHome: String = j3.userHome(),
) {
  /** A seam for tests: runs after the files were looked at and before they are read to be compared with a snapshot. */
  internal var beforeHash: (() -> Unit)? = null

  /** A seam for tests: modes count as they do on Windows. */
  internal var windows = j3.agents.ON_WINDOWS

  /** A seam for tests: the time the system last noted a change of a file. */
  internal var changeTimeOf: (Path) -> FileTime? = { j3.disk.changedAt(it, LinkOption.NOFOLLOW_LINKS) }

  fun read(workDir: String, baseCommit: String?, showJunk: Boolean = false): ThreadChanges =
    gitTurn(workDir) { turn -> readNow(turn, baseCommit, showJunk = showJunk) }

  /**
   * What is not committed: the last commit to the working tree, with the files git does not track yet. The answer's
   * [ThreadChanges.base] is that commit. A repository with no commit has every file as added, and no base.
   */
  fun readUncommitted(workDir: String, showJunk: Boolean = false): ThreadChanges = gitTurn(workDir) { turn ->
    try {
      if (!turn.isRepository) return@gitTurn ThreadChanges(emptyList(), "${j3.shownFullPath(workDir)} is not a git repository.")
      val head = showGit(workDir, "rev-parse", "--verify", "--quiet", "HEAD^{commit}", turn = turn)
      if (!head.ok) {
        // No commit yet: every file is new, so the empty tree is what they are compared with.
        val empty = showGit(workDir, "hash-object", "-t", "tree", "--stdin", stdin = ByteArray(0), turn = turn).takeIf { it.ok }?.output?.takeIf { COMMIT_ID.matches(it) }
                    ?: return@gitTurn ThreadChanges(emptyList(), "git could not tell the empty tree of this repository, so its files cannot be listed.")
        return@gitTurn readNow(turn, empty, showJunk = showJunk, baseIsTree = true).copy(base = null)
      }
      readNow(turn, head.output, showJunk = showJunk)
    }
    catch (_: GitUnavailable) {
      ThreadChanges(emptyList(), "git was not found, so changes cannot be listed.")
    }
  }

  /**
   * What the last turn of the thread [threadId] changed: snapshot [snapshot] of the thread to the folder as it is now.
   * The answer's [ThreadChanges.base] is the commit of the snapshot, and [before] reads the old side of a file from it.
   *
   * A snapshot has the files that git does not track, and it has every file as its bytes on disk. So a file is
   * listed when its bytes differ from the snapshot's, whether the index has it or not. A file that the turn made
   * and that git does not track is added. A file of the snapshot that is gone is deleted.
   * A repository inside the folder is in no snapshot and is not listed.
   *
   * The snapshot is only read: none is taken, no ref is written, and no object is written.
   * A snapshot that cannot be read gives [SNAPSHOT_GONE] and no files.
   */
  fun readThisTurn(workDir: String, threadId: String, snapshot: Int, showJunk: Boolean = false): ThreadChanges = gitTurn(workDir) { turn ->
    val gone = ThreadChanges(emptyList(), SNAPSHOT_GONE)
    try {
      if (!turn.isRepository) return@gitTurn gone
      // The ref is named as the snapshots name it and read as everything here is read: a commit that the
      // repository lacks is not fetched. In the folder's turn with the reading below: no snapshot is dropped between the two.
      val ref = Checkpoints.refOf(threadId, snapshot) ?: return@gitTurn gone
      val commit = showGit(workDir, "rev-parse", "--verify", "--quiet", "$ref^{commit}", turn = turn)
                     .takeIf { it.ok }?.output?.takeIf { OBJECT_ID.matches(it) } ?: return@gitTurn gone
      if (!showGit(workDir, "cat-file", "-e", "$commit^{tree}", turn = turn).ok) return@gitTurn gone
      readNow(turn, commit, snapshot = true, showJunk = showJunk)
    }
    catch (_: GitUnavailable) {
      gone
    }
  }

  /** A seam for tests: gets each git command that looks a branch up or compares two commits, before it runs. */
  internal var beforeBranchGit: ((args: List<String>) -> Unit)? = null

  /**
   * What the branch of the folder has that the local branch [baseBranch] lacks, as a pull request shows it: from the
   * last commit that both have to the folder as it is now, uncommitted work included. The answer's
   * [ThreadChanges.base] is that commit, and [ThreadChanges.ahead] counts the commits since it.
   */
  fun readBranch(workDir: String, baseBranch: String, showJunk: Boolean = false): ThreadChanges = gitTurn(workDir) { turn ->
    fun problem(text: String) = ThreadChanges(emptyList(), text)
    try {
      if (!turn.isRepository) return@gitTurn problem("${j3.shownFullPath(workDir)} is not a git repository.")
      // Said without the name: it is not a name to show either.
      if (!isBranchName(baseBranch)) return@gitTurn problem(BASE_NOT_NAMED)
      val tip = branchTip(turn, baseBranch) ?: return@gitTurn problem("The branch $baseBranch is gone, so there is nothing to compare with.")
      val head = headNow(turn) ?: return@gitTurn problem(NO_COMMIT_YET)
      // What two commits have in common does not change: it is asked once for the two, and the folder is read each time.
      // Not in a clone without its whole history: more of the history can arrive, and the answer for the same two commits changes.
      val key = Triple(workDir, tip, head).takeIf { wholeHistory(Path.of(workDir)) }
      val known = key?.let { synchronized(LEFT_AT) { LEFT_AT[it] } }
      val left = known ?: run {
        // Two ids: git answers with the last commit that both have, and with nothing at all when they have none.
        val merged = branchGit(turn, "merge-base", tip, head)
        val start = merged.output.takeIf { merged.ok && OBJECT_ID.matches(it) }
        if (start == null) {
          val unrelated = !merged.ok && merged.stdout.isEmpty() && merged.errors.isBlank()
          // A clone without its whole history lacks the commit, which is not to say that there is none.
          val shallow = unrelated && branchGit(turn, "rev-parse", "--is-shallow-repository").let { it.ok && it.output == "true" }
          return@gitTurn problem(
            // Said so that it is true also for two branches that have nothing in common anywhere.
            if (shallow) "The history of this repository is not all here (shallow clone), so j3 cannot tell where this branch left $baseBranch."
            else if (unrelated) "This branch and $baseBranch have no commit in common, so they cannot be compared."
            else "j3 could not find the commit where this branch left $baseBranch, so they cannot be compared."
          )
        }
        val ahead = branchGit(turn, "rev-list", "--count", "$start..$head", "--").takeIf { it.ok }?.output?.toIntOrNull()
        // Kept only when both are known: a count that failed is asked for again.
        LeftAt(start, ahead).also { if (ahead != null && key != null) synchronized(LEFT_AT) { LEFT_AT[key] = it } }
      }
      val changes = readNow(turn, left.start, showJunk = showJunk)
      if (changes.problem == null) changes.copy(ahead = left.ahead) else changes
    }
    catch (_: GitUnavailable) {
      problem("git was not found, so changes cannot be listed.")
    }
  }

  /** Where two commits left each other: the last commit that both have, and the commits the second has since. */
  private class LeftAt(val start: String, val ahead: Int?)

  /** The names among [names] that are local branches of the repository at [workDir]. None when that cannot be read. */
  fun localBranches(workDir: String, names: Collection<String>): Set<String> = gitTurn(workDir) { turn ->
    try {
      if (names.isEmpty() || !turn.isRepository) emptySet() else names.filterTo(LinkedHashSet()) { branchTip(turn, it) != null }
    }
    catch (_: GitUnavailable) {
      emptySet()
    }
  }

  /** Runs a git command that looks a branch up or compares two commits. It only shows something ([showGit]). */
  private fun branchGit(turn: GitTurn, vararg args: String): j3.git.GitRun {
    beforeBranchGit?.invoke(args.toList())
    return showGit(turn.folder, *args, turn = turn)
  }

  /**
   * The commit at the tip of the local branch called exactly [name]; null when there is no such branch. Only a plain
   * name goes to git ([isBranchName]), and only as the full name of its ref: git reads it neither as an option nor
   * as an expression. A tag, `HEAD` and `main~1` are no branch.
   */
  private fun branchTip(turn: GitTurn, name: String): String? {
    if (!isBranchName(name)) return null
    val ref = "refs/heads/$name"
    // What show-ref --verify prints is "<commit> <ref>".
    val shown = branchGit(turn, "show-ref", "--verify", ref)
    val (commit, named) = shown.takeIf { it.ok }?.output?.lines()?.singleOrNull()?.split(' ', limit = 2)?.takeIf { it.size == 2 } ?: return null
    return commit.takeIf { named == ref && OBJECT_ID.matches(it) }
  }

  private fun headNow(turn: GitTurn): String? =
    branchGit(turn, "rev-parse", "--verify", "--quiet", "HEAD^{commit}").takeIf { it.ok }?.output?.takeIf { OBJECT_ID.matches(it) }

  /** The local branch that the checkout at [folder] is on. Null when it is on none, and when that cannot be read. */
  fun branchOf(folder: String): String? = try { worktrees.currentBranch(folder) } catch (_: Exception) { null }

  /** The commit that the folder [workDir] is at. Null when it has none, and when that cannot be read. */
  fun head(workDir: String): String? = gitTurn(workDir) { turn ->
    try {
      if (!turn.isRepository) null else headNow(turn)
    }
    catch (_: GitUnavailable) {
      null
    }
  }

  private fun readNow(turn: GitTurn, baseCommit: String?, snapshot: Boolean = false, showJunk: Boolean = false, baseIsTree: Boolean = false): ThreadChanges {
    val workDir = turn.folder
    fun problem(text: String) = ThreadChanges(emptyList(), text)
    try {
      // First, because it explains the other two: a folder that is not a repository has no starting commit either.
      if (!turn.isRepository) return problem("${j3.shownFullPath(workDir)} is not a git repository.")
      if (baseCommit == null && headNow(turn) == null) return problem(NO_COMMIT_YET)
      if (baseCommit == null) return problem("This thread has no starting point recorded, so its changes cannot be listed.")
      // A commit id and nothing else: this value goes onto git's command line.
      if (!COMMIT_ID.matches(baseCommit)) return problem("This thread's starting point is not a commit id, so its changes cannot be listed.")
      if (!showGit(workDir, "cat-file", "-e", "$baseCommit^{${if (baseIsTree) "tree" else "commit"}}", turn = turn).ok) {
        return problem(if (snapshot) SNAPSHOT_GONE else "The commit this thread started from (${baseCommit.take(8)}) is no longer in the repository.")
      }
      // A git command that fails must not look like "nothing changed".
      fun failed(run: j3.git.GitRun) = problem("git could not list this thread's changes: ${run.reason()}")

      // What is uncommitted, and which files git does not track yet. Renames are reported as a delete and an add
      // everywhere here, so every entry is exactly one path.
      val status = showGit(
        workDir, "status", "--porcelain", "-z", "--no-renames", j3.projects.untrackedFlag(workDir, "--untracked-files=all", userHome), SUBMODULES,
        maxOutputBytes = maxOutputBytes, turn = turn,
      )
      if (!status.ok) return failed(status)
      val dirty = HashSet<String>()
      val untracked = ArrayList<String>()
      // The files of the status that the index or the last commit has: such a file is never junk.
      val inIndex = HashSet<String>()
      // The changed files whose names are not valid UTF-8, each by the bytes of its name. Such a name is neither
      // shown nor used as a path: as text it can be the name of another file.
      val unnamed = HashSet<String>()
      fun name(bytes: ByteArray, from: Int): String? = j3.git.textOrNull(bytes, from)
      fun raw(bytes: ByteArray, from: Int) = String(bytes, from, bytes.size - from, Charsets.ISO_8859_1)
      for (bytes in status.rawFields()) {
        if (bytes.size <= 3) continue
        val untrackedEntry = bytes[0] == '?'.code.toByte() && bytes[1] == '?'.code.toByte()
        val path = name(bytes, 3)
        if (path == null) {
          // Only a file that git does not track is a change by this list alone. A folder named as a whole is none.
          if (untrackedEntry && !(snapshot && bytes.last() == '/'.code.toByte())) unnamed += raw(bytes, 3)
          continue
        }
        // A folder that git does not track and names as a whole is a repository of its own: no snapshot has it.
        if (snapshot && path.endsWith("/")) continue
        dirty += path
        if (untrackedEntry) untracked += path else inIndex += path
      }

      // The trailing "--" tells git the id is a revision even if a file happens to have the same name. One command
      // gives two lists: first each entry as `:<mode> <mode> <id> <id> <status>` and its path, then the counts of each file.
      val diff = showGit(
        workDir, "diff", *QUIET_DIFF, "--raw", "--no-abbrev", "--numstat", "-z", "--no-renames", baseCommit, "--",
        maxOutputBytes = maxOutputBytes, turn = turn,
      )
      if (!diff.ok) return failed(diff)
      val fields = diff.rawFields()
      val kinds = HashMap<String, ChangeKind>()
      val inSnapshot = HashMap<String, SnapshotEntry>()
      val repositories = HashSet<String>()
      // An entry starts with `:`, and the next field is its path. A count starts with a digit or `-`.
      var at = 0
      while (at + 1 < fields.size && fields[at].firstOrNull() == ':'.code.toByte()) {
        val facts = fields[at].decodeToString().removePrefix(":").split(' ')
        if (facts.size < 5) return problem("git listed the changes in a form j3 does not know.")
        val rawPath = fields[at + 1]
        val path = name(rawPath, 0)
        at += 2
        if (path == null) {
          // A repository inside the folder is not listed for a snapshot, whatever its name.
          if (!(snapshot && (facts[0] == GITLINK || facts[1] == GITLINK))) unnamed += raw(rawPath, 0)
          continue
        }
        kinds[path] = when (facts[4].firstOrNull()) { 'A' -> ChangeKind.ADDED; 'D' -> ChangeKind.DELETED; else -> ChangeKind.MODIFIED }
        if (snapshot) {
          if (facts[0] == GITLINK || facts[1] == GITLINK) repositories += path
          inSnapshot[path] = SnapshotEntry(facts[0], facts[2])
        }
      }

      val byPath = HashMap<String, FileChange>()
      for (record in fields.subList(at, fields.size).mapNotNull { name(it, 0) }) {
        val parts = record.split('\t', limit = 3)
        if (parts.size < 3) continue
        val (added, removed, path) = parts
        byPath[path] = FileChange(path, kinds[path] ?: ChangeKind.MODIFIED, added.toIntOrNull() ?: 0, removed.toIntOrNull() ?: 0, added == "-", path !in dirty)
      }
      // git compares a snapshot with the files the index names. A file of the snapshot that the index does not
      // name reads as deleted, also when it is there. And git compares a file as its line-end rules convert it, where
      // a snapshot has the bytes on disk. So each file that git calls deleted or changed is compared with the snapshot here.
      val rewritten = HashSet<String>()
      if (snapshot) {
        byPath.keys.removeAll(repositories)
        val there = byPath.values.filter { it.kind != ChangeKind.ADDED }.mapNotNull { change -> inSnapshot[change.path]?.let { change.path to it } }
        val same = sameAsSnapshot(turn, there) ?: return problem("j3 could not list this thread's changes: it could not read a file to compare it with the snapshot.")
        for ((path, _) in there) {
          when (same[path]) {
            true -> byPath.remove(path)
            // A file that git itself compared keeps git's counts.
            false -> if (byPath[path]?.kind == ChangeKind.DELETED) rewritten += path
            // Not there: deleted, as git said.
            null -> {}
          }
        }
        untracked.removeAll { path -> same[path] == true }
      }
      // Junk: a file git does not track, that neither the commit measured from nor the index has, and whose name
      // says so. Taken out before the list is cut and before any file is opened: it is only counted.
      val junk = untracked.filter { it !in byPath && it !in inIndex && junkLine(it) != null }
      val junkLines = junk.mapNotNullTo(java.util.TreeSet()) { junkLine(it) }.toList()
      if (!showJunk && junk.isNotEmpty()) untracked.removeAll(junk.toHashSet())
      val alone = untracked.filterTo(HashSet()) { it !in byPath && it !in inIndex }
      // Untracked files are not in the diff at all. Only as many as will be shown are opened to count their lines:
      // an unignored dependency folder can hold tens of thousands of files.
      val paths = (byPath.keys + untracked).distinct().sorted()
      val root = Path.of(workDir)
      val listed = paths.take(MAX_LISTED)
      val files = ArrayList<FileChange>()
      var uncounted = 0
      // The status leaves out a file that git ignores. So the index itself says which rewritten files it tracks, in one call.
      val rewrittenShown = listed.filter { it in rewritten }
      val indexed = HashSet<String>()
      if (rewrittenShown.isNotEmpty()) {
        val cached = showGit(
          workDir, "--literal-pathspecs", "ls-files", "-z", "--cached", "--", *rewrittenShown.toTypedArray(),
          maxOutputBytes = maxOutputBytes, turn = turn,
        )
        if (!cached.ok) return failed(cached)
        indexed += cached.fields()
      }
      for (path in listed) {
        val tracked = byPath[path]
        if (path in rewritten) {
          // Only as many as are shown are read to count their lines.
          val lines = changedLines(beforeNow(turn, baseCommit, path, MAX_TEXT_BYTES), text(root, path))
          if (lines == null && !knownBinary(root, path)) uncounted++
          files += FileChange(
            path, ChangeKind.MODIFIED, lines?.first ?: 0, lines?.second ?: 0, binary = lines == null, committed = false, untracked = path !in indexed,
          )
          continue
        }
        if (path !in untracked) {
          tracked?.let { files += it }
          continue
        }
        val lines = countLines(root, path)
        if (lines == null && !knownBinary(root, path)) uncounted++
        files += if (tracked != null) {
          // Deleted in a commit and written again since: one changed file, not a deletion plus a new file.
          FileChange(path, ChangeKind.MODIFIED, lines ?: 0, tracked.removed, binary = lines == null, committed = false, untracked = true)
        }
        else {
          FileChange(path, ChangeKind.ADDED, lines ?: 0, 0, binary = lines == null, committed = false, untracked = path in alone)
        }
      }
      return ThreadChanges(files, null, notListed = paths.size - listed.size, uncounted = uncounted, base = baseCommit, unnamed = unnamed.size, junk = junk.size, junkLines = junkLines)
    }
    catch (_: GitUnavailable) {
      return problem("git was not found, so changes cannot be listed.")
    }
  }

  /** The file as it was at [baseCommit]. Null when it did not exist then, is binary, or is larger than [maxBytes]. */
  fun before(workDir: String, baseCommit: String, path: String, maxBytes: Int = MAX_TEXT_BYTES): String? = gitTurn(workDir) { turn ->
    beforeNow(turn, baseCommit, path, maxBytes)
  }

  /** The bytes of the file as it was at [baseCommit], whatever they are; null when it did not exist then or is larger than [maxBytes]. */
  fun beforeBytes(workDir: String, baseCommit: String, path: String, maxBytes: Int): ByteArray? = gitTurn(workDir) { turn ->
    try {
      if (!turn.isRepository) return@gitTurn null
      val spec = "$baseCommit:$path"
      val size = showGit(workDir, "cat-file", "-s", spec, turn = turn).takeIf { it.ok }?.output?.toLongOrNull() ?: return@gitTurn null
      if (size > maxBytes) return@gitTurn null
      showGit(workDir, "show", "--no-ext-diff", "--no-textconv", spec, turn = turn).takeIf { it.ok }?.stdout
    }
    catch (_: GitUnavailable) {
      null
    }
  }

  /** With no [path], [baseCommit] is the id of the bytes themselves. */
  private fun beforeNow(turn: GitTurn, baseCommit: String, path: String?, maxBytes: Int): String? {
    try {
      if (!turn.isRepository) return null
      val spec = if (path == null) baseCommit else "$baseCommit:$path"
      val size = showGit(turn.folder, "cat-file", "-s", spec, turn = turn).takeIf { it.ok }?.output?.toLongOrNull() ?: return null
      if (size > maxBytes) return null
      val content = showGit(turn.folder, "show", "--no-ext-diff", "--no-textconv", spec, turn = turn).takeIf { it.ok }?.stdout
                    ?: return null
      if (looksBinary(content)) return null
      return content.decodeToString()
    }
    catch (_: GitUnavailable) {
      return null
    }
  }

  /** What a snapshot has at a path: the [mode] of the entry and the [id] of its bytes. */
  private class SnapshotEntry(val mode: String, val id: String)

  /** What was found when a file was last compared with a snapshot, and what the file looked like then. [changed] is the time the system noted its last change. */
  private class Compared(val size: Long, val modified: Long, val changed: FileTime?, val fileKey: Any?, val at: Long, val same: Boolean)

  /** When the system last noted a change of [file], which no program can set; null where the system does not say. */
  private fun changeTime(file: Path): FileTime? = try { changeTimeOf(file) } catch (_: Exception) { null }

  /**
   * For each of [entries], a path and what a snapshot has there: whether what lies at the path now is what the
   * snapshot has. A path with nothing there, or with a folder, is not in the answer. Null when a file that is there
   * could not be read.
   *
   * A file is compared as its bytes on disk, as a snapshot has it. j3 reads the bytes itself, with no link followed
   * ([readInside]), and works out the id that git gives them: git would open the path, through a link that lies
   * there by then. A link is compared by the place it names. A file that looks as it did when it was last compared
   * is not read again.
   */
  private fun sameAsSnapshot(turn: GitTurn, entries: List<Pair<String, SnapshotEntry>>): Map<String, Boolean>? {
    val workDir = turn.folder
    val answer = HashMap<String, Boolean>()
    val toHash = ArrayList<Triple<String, SnapshotEntry, BasicFileAttributes>>()
    val changes = HashMap<String, FileTime?>()
    val now = System.currentTimeMillis()
    val root = Path.of(workDir)
    val folders = HashMap<Path, Boolean>()
    for ((path, was) in entries) {
      val file = root.resolve(path).normalize()
      // Behind a link the file is not the folder's: nothing lies at the path then, as git said.
      if (!leadsThroughFolders(root, file, folders)) continue
      val attributes = try { j3.disk.attributesOf(file, LinkOption.NOFOLLOW_LINKS) } catch (_: Exception) { continue }
      when {
        attributes.isDirectory -> {}
        attributes.isSymbolicLink ->
          answer[path] = was.mode == LINK && try { Files.readSymbolicLink(file).toString() == beforeNow(turn, was.id, null, MAX_LINK_BYTES) } catch (_: Exception) { false }
        !attributes.isRegularFile || was.mode == LINK -> answer[path] = false
        // A program that became a plain file, or the other way round, is changed. Windows has no such mode.
        !windows && (was.mode == PROGRAM) != Files.isExecutable(file) -> answer[path] = false
        else -> {
          val known = compared["$workDir\u0000$path\u0000${was.id}"]
          val changed = changeTime(file)
          // A file written in the moment it was compared can have changed since without looking different. A program
          // can set the time of the last write, so the time the system noted counts too: the later of the two.
          val trusted = known != null && known.size == attributes.size() && known.modified == attributes.lastModifiedTime().toMillis() &&
                        known.changed != null && known.changed == changed && known.fileKey == attributes.fileKey() &&
                        known.at - maxOf(known.modified, known.changed.toMillis()) > RACY_MS
          if (trusted) answer[path] = known.same
          else {
            changes[path] = changed
            toHash += Triple(path, was, attributes)
          }
        }
      }
    }
    beforeHash?.invoke()
    if (compared.size > MAX_COMPARED) compared.clear()
    for ((path, was, attributes) in toHash) {
      val id = try {
        readInside(root, path) { blobId(it, was.id) }
      }
      catch (_: java.nio.file.NoSuchFileException) {
        // Gone since it was looked at, or behind a link by now: deleted, as git said.
        continue
      }
      catch (_: java.io.IOException) {
        return null
      }
      answer[path] = id == was.id
      // A file that changed while it was read is compared again the next time.
      if (id == null) continue
      // The change time as it was before the file was read: a write since then gives another one.
      compared["$workDir\u0000$path\u0000${was.id}"] = Compared(attributes.size(), attributes.lastModifiedTime().toMillis(), changes[path], attributes.fileKey(), now, id == was.id)
    }
    return answer
  }

  /**
   * The bytes of the plain file at [path] of the folder [root], the first [max] at most, and whether that is all of
   * them. Null when no plain file lies there or it cannot be read. No link is followed ([readInside]).
   */
  private fun bytes(root: Path, path: String, max: Int): Pair<ByteArray, Boolean>? = try {
    readInside(root, path) { channel ->
      val first = firstBytes(channel, max + 1)
      first.copyOf(minOf(first.size, max)) to (first.size <= max)
    }
  }
  catch (_: Exception) {
    null
  }

  /**
   * What lies at [path] of the folder [root] as text: a file is its text, and a link is the place it names. Null
   * when nothing of the two lies there, or the file is binary, too large to treat as text, or cannot be read.
   */
  private fun text(root: Path, path: String): String? {
    linkPlace(root, path)?.let { return it }
    val (bytes, whole) = bytes(root, path, MAX_TEXT_BYTES) ?: return null
    return if (!whole || looksBinary(bytes)) null else bytes.decodeToString()
  }

  /** The lines added and removed from [before] to [after], counted as git counts them. Null when either is not known, or they are too large to compare. */
  private fun changedLines(before: String?, after: String?): Pair<Int, Int>? {
    if (before == null || after == null) return null
    // Each line with its end: a last line that lost or got its end is a changed line, as for git.
    fun lines(text: String): Array<String> = text.splitToSequence('\n').map { it + "\n" }.toMutableList().also { all ->
      val last = all.removeAt(all.size - 1).removeSuffix("\n")
      if (last.isNotEmpty()) all += last
    }.toTypedArray()
    return try {
      var added = 0
      var removed = 0
      var change = com.intellij.util.diff.Diff.buildChanges(lines(before), lines(after))
      while (change != null) {
        added += change.inserted
        removed += change.deleted
        change = change.link
      }
      added to removed
    }
    catch (_: com.intellij.util.diff.FilesTooBigForDiffException) {
      null
    }
  }

  /** The lines of the text at [path] of the folder [root], as [text] gives it; null when that gives none. A link is the one line that names its place. */
  private fun countLines(root: Path, path: String): Int? {
    val text = text(root, path) ?: return null
    val breaks = text.count { it == '\n' }
    return if (text.isNotEmpty() && !text.endsWith('\n')) breaks + 1 else breaks
  }

  /** True when the start of the file can be read and shows it is not text. A file that cannot be read is not known to be. */
  private fun knownBinary(root: Path, path: String): Boolean = bytes(root, path, BINARY_SNIFF_BYTES)?.let { looksBinary(it.first) } ?: false

  private fun looksBinary(bytes: ByteArray): Boolean {
    for (index in 0 until minOf(bytes.size, BINARY_SNIFF_BYTES)) if (bytes[index] == 0.toByte()) return true
    return false
  }

  private companion object {
    /** The most pairs of commits whose common commit is kept. */
    const val LEFT_AT_KEPT = 64

    /** By folder and the two commits. The pairs asked for longest ago go first. Used under its own lock. */
    val LEFT_AT = object : LinkedHashMap<Triple<String, String, String>, LeftAt>(16, 0.75f, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Triple<String, String, String>, LeftAt>?): Boolean = size > LEFT_AT_KEPT
    }

    const val MAX_TEXT_BYTES = 1_000_000
    const val BINARY_SNIFF_BYTES = 8_000
    const val MAX_LISTED = 200
    val COMMIT_ID = Regex("[0-9a-fA-F]{7,64}")
    const val SUBMODULES = "--ignore-submodules=dirty"
    val QUIET_DIFF = arrayOf("--no-ext-diff", "--no-textconv", SUBMODULES)
    val OBJECT_ID = Regex("[0-9a-f]{40,64}")
    const val NO_COMMIT_YET = "This repository has no commit yet, so there is nothing to compare with."
    const val GITLINK = "160000"
    const val LINK = "120000"
    const val PROGRAM = "100755"
    const val MAX_LINK_BYTES = 16 * 1024
    const val MAX_COMPARED = 50_000
    /** A file changed less than this long before it was compared is compared again the next time. */
    const val RACY_MS = 3_000L

    /** What comparing a file with a snapshot gave, by folder, path and the id of the snapshot's bytes. Any thread reads and writes it. */
    val compared = java.util.concurrent.ConcurrentHashMap<String, Compared>()
  }
}
