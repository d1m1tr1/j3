package j3.worktrees

import j3.J3Paths
import j3.git.GitUnavailable
import j3.git.runGit
import j3.git.showGit
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * A thread's own checkout: where it is, the branch made for it, and the commit it was cut from. [baseBranch] is the
 * local branch that was at that commit: the branch that was asked for, else the branch the checkout was on.
 */
data class Worktree(
  val path: String, val branch: String, val baseCommit: String, val baseBranch: String? = null,
  /**
   * The folder with every link resolved, and which folder it was ([j3.ui.panel.folderIdentity]): both taken the
   * moment j3 made the empty folder, before git put the checkout there. Null when that could not be read.
   */
  val real: String? = null, val identity: String? = null,
)

/**
 * What would be lost if a worktree were removed now. [ignoredEntries] are files and folders git ignores: usually build
 * output, sometimes a local `.env`. They do not make a worktree unsafe to remove, but they are deleted with it, so
 * whoever offers the removal has to say so.
 */
data class WorktreeStatus(val exists: Boolean, val uncommittedFiles: Int, val unsavedCommits: Int, val ignoredEntries: Int = 0) {
  val safeToRemove: Boolean get() = !exists || (uncommittedFiles == 0 && unsavedCommits == 0)
}

/** One worktree as git lists it: its folder (null when its name is not text), the branch checked out in it when there is one, and whether it is on no branch. */
data class WorktreeEntry(val path: String?, val branch: String?, val detached: Boolean)

/** As [worktreeEntries] of a text, from the bytes git wrote. A path that is not UTF-8 is null: it is no path j3 can name. */
fun worktreeEntries(listed: ByteArray): List<WorktreeEntry> {
  // A record is the fields of one worktree, each ended by NUL; an empty field ends the record. A path is taken whole:
  // it may hold a line break, and then a line of it can read like a field. It is read strictly: bytes that are not
  // text would become another name, and that name can be the name of another folder.
  val entries = ArrayList<WorktreeEntry>()
  var open = false
  var path: String? = null
  var branch: String? = null
  var detached = false
  fun close() {
    if (open) entries += WorktreeEntry(path, branch, detached)
    open = false
    path = null
    branch = null
    detached = false
  }
  val head = "worktree ".toByteArray()
  var from = 0
  for (at in 0..listed.size) {
    if (at < listed.size && listed[at] != 0.toByte()) continue
    val field = listed.copyOfRange(from, at)
    from = at + 1
    if (field.isEmpty()) {
      close()
      continue
    }
    if (field.size >= head.size && head.indices.all { field[it] == head[it] }) {
      close()
      open = true
      path = j3.git.textOrNull(field, head.size)
      continue
    }
    val text = j3.git.textOrNull(field) ?: continue
    when {
      text.startsWith("branch refs/heads/") -> branch = text.removePrefix("branch refs/heads/")
      text == "detached" -> detached = true
    }
  }
  close()
  return entries
}

/** The worktrees in the answer [listed] of `git worktree list --porcelain -z`, as text. */
fun worktreeEntries(listed: String): List<WorktreeEntry> = worktreeEntries(listed.toByteArray())

/** Something about a worktree went wrong. The message is written for the user. */
class WorktreeException(message: String) : Exception(message)

/** What a look at a folder says: it is a repository, it is none, or git could not be read and nobody knows. */
enum class RepositoryRead { REPOSITORY, NONE, UNREAD }

/** The folder worktrees are made in, as the settings name it. Set when the settings are read and when they change. */
object WorktreeRoot {
  @Volatile
  var configured: String? = null

  /** What new thread branches start with, as the settings say it. */
  @Volatile
  var prefix: String? = null

  fun current(): Path = worktreesRoot(configured)
}

/** What new thread branches start with for the [setting]: the setting when git allows it there, else `j3/`. */
fun branchPrefixOf(setting: String?): String {
  val trimmed = setting?.trim()?.takeIf { it.isNotEmpty() } ?: return j3.settings.DEFAULT_BRANCH_PREFIX
  return if (j3.settings.branchPrefixProblem(trimmed) == null) trimmed else j3.settings.DEFAULT_BRANCH_PREFIX
}

/**
 * The folder worktrees are made in for the [setting] of the user: an absolute path, or one that starts with `~/`.
 * Anything else, and no setting, gives `worktrees` in j3's home. A worktree that exists stays where it is: its
 * thread keeps its path.
 */
fun worktreesRoot(setting: String?): Path = worktreesRootFor(setting, System.getProperty("user.home"), J3Paths.inTest())

/** [worktreesRoot] for the user whose folder is [userHome]; in a [test] a setting that leads into that user's `.j3` fails, as the home itself does. */
fun worktreesRootFor(setting: String?, userHome: String, test: Boolean): Path {
  val text = setting?.trim().orEmpty()
  val named = try {
    when {
      text.startsWith("~/") -> Path.of(userHome, text.removePrefix("~/"))
      else -> Path.of(text)
    }
  }
  catch (_: java.nio.file.InvalidPathException) {
    return J3Paths.worktrees()
  }
  // Looked at as it is written: two dots after a link lead to the folder above what the link leads to.
  return if (text.isEmpty() || !named.isAbsolute) J3Paths.worktrees() else J3Paths.checked(named, userHome, test).normalize()
}

/**
 * Makes and removes git worktrees for threads, under `<root>/<repository folder name>/<slug>`, each on a new branch
 * `<prefix><slug>` (`j3/` unless the settings say another) cut from the repository's current HEAD. The user's main checkout is never changed, nothing is pushed and
 * no branch is ever deleted: removing a worktree removes its folder and leaves its branch.
 *
 * Plain git on the command line, so it works the same with or without a window open.
 */
class WorktreeManager(
  /** Asked each time a worktree is made: the settings can be read, or changed, after this was made. */
  private val rootNow: () -> Path = WorktreeRoot::current,
  /** The same for what the new branch's name starts with. */
  private val prefixNow: () -> String = { branchPrefixOf(WorktreeRoot.prefix) },
) {
  constructor(root: Path) : this({ root })

  /** A seam for tests: asked before each git command of this manager, with the folder as it is given to git. An answer that is not null is used, and the command is not run. */
  internal var beforeGit: ((dir: String, args: List<String>) -> j3.git.GitRun?)? = null

  /**
   * True when [folder] is the top folder of a git checkout. A folder that merely lies somewhere inside a repository does
   * not count: git would answer for the repository around it, and a worktree made "from this folder" would really be a
   * worktree of that other repository.
   */
  fun isRepository(folder: String): Boolean {
    val path = Path.of(folder)
    if (!Files.isDirectory(path)) return false
    val top = try { read(folder, "rev-parse", "--show-toplevel") } catch (_: WorktreeException) { return false }
    if (!top.ok || top.output.isEmpty()) return false
    return try {
      Path.of(top.output).toRealPath() == path.toRealPath()
    }
    catch (_: IOException) {
      false
    }
  }

  /** [isRepository] with three answers: a git that could not be run, or did not answer, is not "no repository". */
  fun repositoryRead(folder: String): RepositoryRead {
    val path = Path.of(folder)
    if (!Files.isDirectory(path)) return RepositoryRead.NONE
    val top = try { read(folder, "rev-parse", "--show-toplevel") } catch (_: WorktreeException) { return RepositoryRead.UNREAD }
    // git did not end by itself, or its answer was not read to its end.
    if (top.exit == null) return RepositoryRead.UNREAD
    // git says no. In a folder that has a `.git` of its own that is a repository git could not read, not a plain folder.
    if (!top.ok) return if (Files.exists(path.resolve(".git"), java.nio.file.LinkOption.NOFOLLOW_LINKS)) RepositoryRead.UNREAD else RepositoryRead.NONE
    if (top.output.isEmpty()) return RepositoryRead.NONE
    return try {
      if (Path.of(top.output).toRealPath() == path.toRealPath()) RepositoryRead.REPOSITORY else RepositoryRead.NONE
    }
    catch (_: IOException) {
      RepositoryRead.UNREAD
    }
  }

  fun headCommit(folder: String): String? {
    if (!isRepository(folder)) return null
    // Only the id of a commit is an answer.
    return read(folder, "rev-parse", "HEAD").takeIf { it.ok }?.output?.takeIf { it.matches(COMMIT_ID) }
  }

  /**
   * The local branch that the checkout at [folder] is on. Null when it is on none, for a folder that is not a
   * repository, and for a branch whose name is not a plain one ([j3.git.isBranchName]).
   */
  fun currentBranch(folder: String): String? {
    if (!isRepository(folder)) return null
    // The full name of the ref: a checkout that is on no branch gives none.
    val ref = read(folder, "symbolic-ref", "-q", "HEAD").takeIf { it.ok }?.output ?: return null
    // Only a plain name is a name to keep: it is shown, and it is looked up as a ref later.
    return ref.removePrefix("refs/heads/").takeIf { ref.startsWith("refs/heads/") && j3.git.isBranchName(it) }
  }

  /**
   * Whether the checkout of [folder] is on no branch: true when git says so itself, false when it is on one, and
   * null when git could not say. A read that failed is not "on no branch".
   */
  fun detached(folder: String): Boolean? = try {
    if (!isRepository(folder)) null
    // Git names the branch, or says `HEAD` for a checkout on none. No answer is no answer.
    else read(folder, "rev-parse", "--abbrev-ref", "HEAD").takeIf { it.ok }?.let { it.output.trim() == "HEAD" }
  }
  catch (_: Exception) {
    null
  }

  /**
   * The commit at the tip of the local branch called exactly [name]; null when there is no such branch. The name is
   * looked up as a ref and never read as an expression: `main~1`, a tag or `HEAD` is not a branch.
   */
  private fun branchCommit(repository: String, name: String): String? {
    if (name.isEmpty()) return null
    // show-ref --verify takes a full ref name and nothing else; what it prints is "<commit> <ref>".
    val shown = read(repository, "show-ref", "--verify", "refs/heads/$name")
    val (commit, ref) = shown.takeIf { it.ok }?.output?.lines()?.singleOrNull()?.split(' ', limit = 2)?.takeIf { it.size == 2 } ?: return null
    return commit.takeIf { ref == "refs/heads/$name" && it.matches(COMMIT_ID) }
  }

  /** The repository's local branches by name, at most [BRANCH_LIMIT] of them. Empty for a folder that is not a repository. */
  fun branches(repository: String): List<String> {
    if (!Files.isDirectory(Path.of(repository)) || !isRepository(repository)) return emptyList()
    val listed = read(repository, "for-each-ref", "--format=%(refname:short)", "refs/heads")
    return if (listed.ok) listed.output.lines().filter { it.isNotBlank() }.take(BRANCH_LIMIT) else emptyList()
  }

  /** Whether [repository] has the local branch [branch]. False for a folder that is not a repository. */
  fun branchExists(repository: String, branch: String): Boolean =
    Files.isDirectory(Path.of(repository)) && isRepository(repository) && branchCommit(repository, branch) != null

  /**
   * Whether [repository] has the local branch [branch]: true, false, or null when that could not be learned (the
   * folder is no repository now, or git gave no answer). A look that failed never says the branch is gone.
   */
  fun branchThere(repository: String, branch: String): Boolean? {
    if (branch.isEmpty()) return false
    val folder = try { Files.isDirectory(Path.of(repository)) && isRepository(repository) } catch (_: Exception) { false }
    if (!folder) return null
    // The refs under that name are listed and the name is looked for among them as it is written: a name is never read as a pattern.
    val listed = try { read(repository, "for-each-ref", "--format=%(refname)", "refs/heads/$branch") } catch (_: WorktreeException) { return null }
    if (!listed.ok) return null
    return listed.output.lines().any { it == "refs/heads/$branch" }
  }

  /**
   * Makes the worktree at [path] again, on its [branch], after its folder was deleted outside j3. Git still lists
   * the worktree that is gone, with the branch checked out in it: that one entry is overridden. No other entry is
   * touched: `git worktree prune` is not run, because it would also drop a worktree whose folder is only out of
   * reach, as on a volume that is not mounted, with what was staged in it. Nothing is made where something is, and a
   * branch that another worktree has checked out is not checked out a second time. The branch is checked out as it
   * is; what was not committed in the folder that is gone went with it.
   */
  fun recreate(repository: String, path: String, branch: String) {
    if (!isRepository(repository)) throw WorktreeException("$repository is not a git repository, so the folder cannot be made from it.")
    val folder = Path.of(path)
    if (Files.exists(folder, java.nio.file.LinkOption.NOFOLLOW_LINKS)) throw WorktreeException("$path is there, so nothing was made.")
    if (branchCommit(repository, branch) == null) throw WorktreeException("The branch $branch no longer exists, so the folder cannot be made from it.")
    val parent = folder.toAbsolutePath().parent
    if (parent != null) Files.createDirectories(parent)
    // The folder as git writes it: its parent as it really is, and its name.
    val mine = setOfNotNull(folder.toAbsolutePath().normalize().toString(), runCatching { parent?.toRealPath()?.resolve(folder.fileName)?.toString() }.getOrNull())
    val listed = read(repository, "worktree", "list", "--porcelain", "-z")
    if (!listed.ok) throw WorktreeException("git could not list the worktrees of $repository, so nothing was made.")
    var stale = false
    for (entry in worktreeEntries(listed.raw)) {
      // A folder whose name is not text is never this one: this one was named in text.
      if (entry.path == null || entry.path !in mine) {
        val where = entry.path ?: "a folder whose name cannot be read"
        if (entry.branch == branch) throw WorktreeException("The branch $branch is checked out in $where, so it is not checked out a second time.")
        continue
      }
      // The entry git has for this very place is overridden below: only when it is the entry of this branch. An entry
      // of another branch, or of no branch, is somebody else's worktree, with an index of its own.
      if (entry.branch != branch) {
        val theirs = if (entry.branch == null) "no branch" else "the branch ${entry.branch}"
        throw WorktreeException("Git lists $path as the worktree of $theirs, so nothing was made.")
      }
      stale = true
    }
    // `-f` only over the one entry that was matched: this very path, on this branch, whose folder is missing. It does
    // not override a lock. With no such entry nothing is overridden, whatever git finds at the place meanwhile.
    if (stale) git(repository, "worktree", "add", "-f", path, branch).orThrow() else git(repository, "worktree", "add", path, branch).orThrow()
  }

  /**
   * Creates a worktree named after [title], on a new branch that starts from [baseBranch], or from where the
   * checkout is when that is null. The answer names the branch it started from, when there is one. A name already taken by a folder or a branch gets a number appended.
   */
  fun create(repository: String, title: String, baseBranch: String? = null): Worktree {
    if (!isRepository(repository)) throw WorktreeException("$repository is not a git repository, so a worktree cannot be made from it.")
    // Asked before the commit: a checkout that moves on between the two gives a branch that is not at the commit, and no name.
    val on = if (baseBranch == null) currentBranch(repository) else baseBranch
    val base = if (baseBranch == null) headCommit(repository) ?: throw WorktreeException("$repository has no commits yet, so a worktree cannot be made from it.")
               else branchCommit(repository, baseBranch)
                    ?: throw WorktreeException("The branch $baseBranch was not found in $repository, so a worktree cannot start from it.")
    val parent = rootNow().resolve(Path.of(repository).fileName.toString())
    val name = slug(title)
    for (attempt in 1..MAX_ATTEMPTS) {
      val candidate = if (attempt == 1) name else "$name-$attempt"
      val path = parent.resolve(candidate)
      val branch = prefixNow() + candidate
      if (Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS) || read(repository, "show-ref", "--verify", "--quiet", "refs/heads/$branch").ok) continue
      Files.createDirectories(parent)
      // j3 makes the empty folder itself and notes at once which folder it is: git puts the checkout into that one.
      // A folder that somebody made in this moment is not taken.
      try { Files.createDirectory(path) } catch (_: java.nio.file.FileAlreadyExistsException) { continue }
      val identity = j3.ui.panel.folderIdentity(path)
      val real = runCatching { path.toRealPath().toString() }.getOrNull()
      try {
        git(repository, "worktree", "add", "-b", branch, path.toString(), base).orThrow()
      }
      catch (e: Exception) {
        // Only the empty folder that was made here goes: a folder with anything in it, and whatever else stands there by now, is left.
        runCatching { if (identity != null && j3.ui.panel.folderIdentity(path) == identity && Files.isDirectory(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) Files.delete(path) }
        throw e
      }
      // The name is recorded only for a branch that is at the commit the worktree starts from.
      return Worktree(path.toString(), branch, base, on?.takeIf { baseBranch != null || branchCommit(repository, it) == base }, real, identity)
    }
    throw WorktreeException("Could not find a free worktree name starting with \"$name\".")
  }

  fun status(worktree: String): WorktreeStatus {
    if (!Files.isDirectory(Path.of(worktree))) return WorktreeStatus(false, 0, 0)
    if (!isRepository(worktree)) throw WorktreeException("$worktree is not a git worktree, so j3 cannot tell what is in it.")
    // Every untracked file, whatever the user's own git settings hide, and ignored entries marked "!!".
    // What is changed inside a submodule is counted below: for that git would start a git of its own in the
    // submodule, and a command that only reads starts no process.
    val entries = read(worktree, "status", "--porcelain", "--untracked-files=all", "--ignored", SUBMODULES).orThrow().lines().filter { it.isNotBlank() }
    val ignored = entries.count { it.startsWith("!!") }
    val top = try { Path.of(worktree).toRealPath() } catch (_: IOException) { throw WorktreeException("$worktree cannot be opened, so j3 cannot tell what is in it.") }
    val uncommitted = entries.size - ignored + uncommittedInSubmodules(top, top, MAX_SUBMODULE_DEPTH)
    // A question that failed is not an answer "no branch": with no branch named, every commit of this one counts as saved.
    val branch = read(worktree, "branch", "--show-current").orThrow()
    // Commits that only this worktree's branch has: gone for practical purposes if the branch is later cleaned up,
    // and the thing a user most regrets losing. A commit that any other branch or any remote has is safe.
    val others = if (branch.isEmpty()) arrayOf("--branches", "--remotes") else arrayOf("--exclude=$branch", "--branches", "--remotes")
    // An answer that is not a number must not be read as "none": that would call a worktree safe that may not be.
    val unsaved = read(worktree, "rev-list", "--count", "HEAD", "--not", *others).orThrow().toIntOrNull()
                  ?: throw WorktreeException("git could not say which commits in $worktree exist nowhere else.")
    return WorktreeStatus(true, uncommitted, unsaved, ignored)
  }

  /**
   * How many files are not committed inside the submodules of the checkout [folder], and inside theirs, [depth]
   * levels down. Each submodule that is checked out is asked by a command of its own, which runs nothing the
   * submodule is set up to run. A submodule that cannot be asked fails the count: it must not read as "nothing there".
   * So does a submodule that does not lie in the worktree [top] ([submoduleFolder]).
   */
  private fun uncommittedInSubmodules(top: Path, folder: Path, depth: Int): Int {
    val staged = try {
      beforeGit?.invoke(folder.toString(), listOf("ls-files", "--stage", "-z"))
      ?: showGit(folder.toString(), "ls-files", "--stage", "-z", maxOutputBytes = MAX_INDEX_LIST_BYTES, folder = top.toString())
    }
    catch (_: GitUnavailable) {
      throw WorktreeException("git was not found. Install git to use worktrees.")
    }
    if (!staged.ok) throw WorktreeException(staged.reason())
    var count = 0
    for (entry in staged.rawFields()) {
      // `<mode> <id> <stage>`, a tab, the path.
      val tab = entry.indexOf('\t'.code.toByte())
      if (tab < 0 || !entry.decodeToString(0, tab).startsWith("$GITLINK ")) continue
      val path = j3.git.textOrNull(entry, tab + 1)
      if (path == null) {
        // A name that is no text names no folder j3 can open: counted, so the checkout is not called clean.
        count++
        continue
      }
      // Not checked out: nothing can be changed in it.
      val submodule = submoduleFolder(top, folder, path) ?: continue
      if (depth <= 0) throw WorktreeException("$folder has submodules inside submodules, deeper than j3 looks.")
      // The git for it is no file of the worktree, as for the worktree itself.
      count += git(submodule.toString(), "status", "--porcelain", "--untracked-files=all", SUBMODULES, reading = true, within = top.toString()).orThrow().lines().count { it.isNotBlank() }
      count += uncommittedInSubmodules(top, submodule, depth - 1)
      // The answers count only when the path still leads to the folder that was asked.
      if (submoduleFolder(top, folder, path) != submodule) throw WorktreeException("The submodule $path of $folder changed while j3 looked at it.")
    }
    return count
  }

  /**
   * The folder of the submodule at [path] of the checkout [folder], with every link followed; null when the
   * submodule is not checked out. Every step from [folder] down is a folder and no link, and the folder lies in
   * the worktree [top]. A link on the way would send the command for the submodule to another place. Fails otherwise.
   */
  private fun submoduleFolder(top: Path, folder: Path, path: String): Path? {
    fun outside() = WorktreeException("The submodule $path is not a folder inside $folder, so j3 cannot tell what is in it.")
    val none = java.nio.file.LinkOption.NOFOLLOW_LINKS
    var at = folder
    for (part in path.split('/')) {
      if (part.isEmpty() || part == "." || part == "..") throw outside()
      val attributes = try {
        at = at.resolve(part)
        Files.readAttributes(at, java.nio.file.attribute.BasicFileAttributes::class.java, none)
      }
      catch (_: java.nio.file.NoSuchFileException) {
        return null
      }
      catch (_: IOException) {
        throw outside()
      }
      catch (_: java.nio.file.InvalidPathException) {
        throw outside()
      }
      if (attributes.isSymbolicLink) throw outside()
      // A file on the way: there is no folder to look into, and the checkout's own status names the change.
      if (!attributes.isDirectory) return null
    }
    if (!Files.exists(at.resolve(".git"), none)) return null
    val real = try { at.toRealPath() } catch (_: IOException) { throw outside() }
    if (real == top || !real.startsWith(top)) throw outside()
    return real
  }

  /**
   * The branch the checkout in [folder] is on, empty for none, and the folder of the repository it belongs to. A
   * repository and its worktrees have that folder in common. Null when git cannot say.
   */
  fun checkout(folder: String): Pair<String, Path>? {
    val branch = read(folder, "branch", "--show-current").takeIf { it.ok }?.output ?: return null
    val common = read(folder, "rev-parse", "--git-common-dir").takeIf { it.ok }?.output?.takeIf { it.isNotEmpty() } ?: return null
    return try {
      branch to Path.of(folder).resolve(common).toRealPath()
    }
    catch (_: IOException) {
      null
    }
  }

  /** Removes the worktree's folder, leaving its branch. Refuses when work would be lost, unless [evenWithWork]. */
  fun remove(repository: String, worktree: String, evenWithWork: Boolean = false) {
    val status = status(worktree)
    if (!status.exists) {
      forgetMissing(repository, worktree)
      return
    }
    if (!status.safeToRemove && !evenWithWork) {
      val parts = listOfNotNull(
        status.uncommittedFiles.takeIf { it > 0 }?.let { "$it uncommitted ${if (it == 1) "file" else "files"}" },
        status.unsavedCommits.takeIf { it > 0 }?.let { "$it ${if (it == 1) "commit that exists" else "commits that exist"} nowhere else" },
      )
      throw WorktreeException("This worktree has ${parts.joinToString(" and ")}. It was not removed.")
    }
    val args = if (evenWithWork) arrayOf("worktree", "remove", "--force", worktree) else arrayOf("worktree", "remove", worktree)
    git(repository, *args).orThrow()
  }

  /** The folder at [worktree] as git may write it: as given, and with its parent as it really is. */
  private fun namesOf(worktree: String): Set<String> {
    val folder = Path.of(worktree).toAbsolutePath().normalize()
    return setOfNotNull(folder.toString(), runCatching { folder.parent?.toRealPath()?.resolve(folder.fileName)?.toString() }.getOrNull())
  }

  /** Whether git lists a worktree at [worktree] in [repository]. True when git gives no answer: a look that failed never says gone. */
  fun lists(repository: String, worktree: String): Boolean {
    val listed = try { read(repository, "worktree", "list", "--porcelain", "-z") } catch (_: WorktreeException) { return true }
    if (!listed.ok) return true
    val mine = namesOf(worktree)
    return worktreeEntries(listed.raw).any { it.path == null || it.path in mine }
  }

  /**
   * Makes git forget the one worktree at [worktree], whose folder is missing. `git worktree remove --force` is tried
   * first. When git refuses, only that worktree's own folder under `worktrees` in the common git folder is deleted,
   * and only when its `gitdir` file names the missing path. `git worktree prune` is never run: it would also drop a
   * worktree whose folder is only out of reach.
   */
  private fun forgetMissing(repository: String, worktree: String) {
    if (git(repository, "worktree", "remove", "--force", worktree).ok) return
    val listed = read(repository, "worktree", "list", "--porcelain", "-z")
    if (!listed.ok) throw WorktreeException("git could not list the worktrees of $repository, so $worktree was not forgotten.")
    val mine = namesOf(worktree)
    if (worktreeEntries(listed.raw).none { it.path in mine }) return
    val common = read(repository, "rev-parse", "--git-common-dir").takeIf { it.ok }?.output?.takeIf { it.isNotEmpty() }
                 ?: throw WorktreeException("git could not say where the worktrees of $repository are kept.")
    val admin = Path.of(repository).resolve(common).resolve("worktrees")
    val own = try {
      Files.newDirectoryStream(admin).use { folders ->
        folders.firstOrNull { entry ->
          val named = try { Files.readString(entry.resolve("gitdir")).trim() } catch (_: IOException) { return@firstOrNull false }
          named in mine.map { "$it/.git" }
        }
      }
    }
    catch (_: IOException) {
      null
    }
    if (own == null || own.parent != admin) throw WorktreeException("git would not forget $worktree, and its own folder was not found.")
    own.toFile().deleteRecursively()
  }

  /** [output] is what git printed as its answer, and [raw] the bytes of it, for a NUL-separated answer; warnings and errors are kept apart in [errors] so they are never parsed as data. */
  private class GitResult(val ok: Boolean, val output: String, val errors: String, val raw: ByteArray = ByteArray(0), val exit: Int? = null) {
    fun orThrow(): String {
      if (!ok) {
        val line = (errors.lines() + output.lines()).lastOrNull { it.isNotBlank() }
        throw WorktreeException(line?.removePrefix("fatal: ")?.removePrefix("error: ") ?: "git failed.")
      }
      return output
    }
  }

  /** A command that only reads: it runs nothing that the repository is set up to run ([showGit]). */
  private fun read(dir: String, vararg args: String): GitResult = git(dir, *args, reading = true)

  /** [within]: for a command that only reads, the worktree that [dir] lies in, when it is not [dir] itself. */
  private fun git(dir: String, vararg args: String, reading: Boolean = false, within: String = dir): GitResult {
    val run = try {
      beforeGit?.invoke(dir, args.toList()) ?: if (reading) showGit(dir, *args, folder = within) else runGit(dir, *args)
    }
    catch (_: GitUnavailable) {
      throw WorktreeException("git was not found. Install git to use worktrees.")
    }
    return GitResult(run.ok, run.output, run.errors, run.stdout, run.exit)
  }

  private companion object {
    const val MAX_ATTEMPTS = 50
    val COMMIT_ID = Regex("[0-9a-f]{40,64}")
    const val BRANCH_LIMIT = 200
    const val SUBMODULES = "--ignore-submodules=dirty"
    const val GITLINK = "160000"
    const val MAX_SUBMODULE_DEPTH = 8
    /** The most the list of a checkout's index may take: a large checkout has many files. */
    const val MAX_INDEX_LIST_BYTES = 128 * 1024 * 1024
  }
}
