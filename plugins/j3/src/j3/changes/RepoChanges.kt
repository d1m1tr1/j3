package j3.changes

import j3.git.CommitSelection
import j3.git.commitSelection
import j3.repos.Repo
import j3.repos.RepoKind
import j3.repos.repoLabel

/** The recorded commit of the submodule at [path] of a repository went from [from] to [to]. Both are empty when they could not be read. */
data class PointerMove(val path: String, val from: String, val to: String)

/**
 * What is uncommitted in one repository of a place. [branch] is the branch it is on, null when it is on none: then
 * [head] is its commit, short. [changes] are its own files, null while they are not read. [pointers] are its
 * submodules whose recorded commit is another now: they are no files of [changes]. [notRead] says the repository is
 * beyond the number that is read for one place.
 */
data class RepoChanges(
  val repo: Repo, val branch: String?, val changes: ThreadChanges?, val pointers: List<PointerMove> = emptyList(), val head: String? = null,
  val notRead: Boolean = false,
)

/**
 * The repository that a thread in [folder] works in: the initialised repository of [repos] whose root is the
 * folder. Null for a folder that is no repository itself.
 */
fun ownRepo(folder: String, repos: List<Repo>): Repo? = repos.firstOrNull { it.initialised && it.root == folder }

/**
 * Whether a thread that works in [folder] has several repositories and no tree of its own: the folder holds
 * repositories and is none itself. Such a thread lists what is uncommitted in each, and has no other scope. A
 * repository with submodules, or with a repository in a folder that it ignores, is one repository for its thread
 * ([otherRepos]). [repos] are the repositories of the place of the thread.
 */
fun severalRepositories(repos: List<Repo>, folder: String): Boolean = repos.any { it.initialised } && ownRepo(folder, repos) == null

/**
 * The repositories of the place besides the own one of a thread in [folder]: its submodules, and what else was
 * found below it. Each has a head of its own under the files of the thread. None for a folder that is no repository.
 */
fun otherRepos(folder: String, repos: List<Repo>): List<Repo> = if (ownRepo(folder, repos) == null) emptyList() else repos.filter { it.root != folder }

/** The most repositories of one place whose changes are read. */
const val REPOS_READ_MAX = 12

/** What a repository beyond [REPOS_READ_MAX] says in place of its files. */
const val NOT_READ = "not read: open this repository's thread"

/** The head of one repository in Changes: `backend · main · 3 files`. [note] is a line in place of files: a problem, or [NOT_READ]. */
data class RepoHead(val root: String, val label: String, val note: String? = null)

private fun filesText(count: Int): String = if (count == 1) "1 file" else "$count files"

/** Every changed file of [changes], listed or not. */
private fun fileCount(changes: RepoChanges): Int = (changes.changes?.let { it.files.size + it.notListed + it.unnamed } ?: 0) + changes.pointers.size

/** The changed files of every repository of [all] together, a moved pointer as one. */
fun repoFileCount(all: List<RepoChanges>): Int = all.sumOf { fileCount(it) }

/**
 * The heads of Changes for [all], in their order: one for each repository with something to show. A repository
 * with nothing uncommitted has none. [repos] are the repositories of the place: a submodule is named under its
 * repository, `backend › libs/proto`, and a repository on no branch says `detached at 3f2a9c1`.
 */
fun repoHeads(all: List<RepoChanges>, repos: List<Repo>): List<RepoHead> = all.mapNotNull { read ->
  val name = repoLabel(read.repo, repos)
  val where = read.branch ?: read.head?.let { "detached at $it" }
  val changes = read.changes
  when {
    read.notRead -> RepoHead(read.repo.root, name, NOT_READ)
    changes == null -> RepoHead(read.repo.root, "$name · reading…")
    changes.problem != null -> RepoHead(read.repo.root, listOfNotNull(name, where).joinToString(" · "), changes.problem)
    fileCount(read) == 0 -> null
    else -> RepoHead(read.repo.root, listOfNotNull(name, where, filesText(fileCount(read))).joinToString(" · "))
  }
}

/** The row of a moved pointer: `submodule pointer moved a1b2c3 → d4e5f6`, and without the commits when they are not known. */
fun pointerText(move: PointerMove): String =
  if (move.from.isEmpty() || move.to.isEmpty()) "submodule pointer moved" else "submodule pointer moved ${move.from.take(7)} → ${move.to.take(7)}"

/**
 * [read] with the changes of the paths of its [submodules] taken out of its files and made its pointers. git lists
 * a submodule that is at another commit as one changed path of its repository: that is the pointer, and what is
 * changed inside the submodule is listed under the submodule alone. [ids] gives the recorded commit and the commit
 * the submodule is at, null when they could not be read.
 */
fun withPointers(read: RepoChanges, submodules: List<Repo>, ids: (path: String) -> Pair<String, String>?): RepoChanges {
  val changes = read.changes ?: return read
  val paths = submodules.filter { it.kind == RepoKind.SUBMODULE && it.parent == read.repo.root }.map { it.root.removePrefix(read.repo.root).trim('/') }.toSet()
  // A pointer that is committed already is a change of the list as any other: there is nothing of it to commit.
  val (moved, files) = changes.files.partition { it.path in paths && !it.committed }
  if (moved.isEmpty()) return read
  return read.copy(changes = changes.copy(files = files), pointers = moved.map { change -> ids(change.path)?.let { PointerMove(change.path, it.first, it.second) } ?: PointerMove(change.path, "", "") })
}

private fun hasUncommitted(read: RepoChanges): Boolean = read.pointers.isNotEmpty() || read.changes?.let { it.problem == null && it.files.any { file -> !file.committed } } == true

/** The repositories a commit can act on: those with something uncommitted, in their order. The commit area offers them when there are several. */
fun commitChoices(all: List<RepoChanges>): List<Repo> = all.filter(::hasUncommitted).map { it.repo }

/**
 * The one repository a commit acts on. The repository that was [picked] in the commit area, by its root, for as
 * long as it is a repository of the place: also when it has nothing uncommitted any more, so that a press of
 * Commit is never sent to another repository than the one the user chose. Else the repository of the [selected] row, which is the full path of a file: the
 * deepest repository that holds it. Else the first with something uncommitted. Null when none has.
 */
fun commitTarget(all: List<RepoChanges>, selected: String?, picked: String?): Repo? {
  val choices = commitChoices(all)
  all.firstOrNull { it.repo.root == picked && !it.notRead }?.let { return it.repo }
  val ofRow = selected?.let { path -> choices.filter { path == it.root || path.startsWith(it.root.trimEnd('/') + "/") }.maxByOrNull { it.root.length } }
  return ofRow ?: choices.firstOrNull()
}

/**
 * The repository a commit acts on for a thread that works in its [own] repository, in a place with [others]. The
 * own one, unless another was [picked], by its root, or the user stands on a row of another one that has something
 * uncommitted ([selected] is the full path of that row's file). A pick of the own repository holds on any row.
 */
fun targetBesideOwn(own: Repo, others: List<RepoChanges>, selected: String?, picked: String?): Repo {
  if (picked == own.root) return own
  others.firstOrNull { it.repo.root == picked && !it.notRead }?.let { return it.repo }
  val ofRow = selected?.let { path -> commitChoices(others).filter { path == it.root || path.startsWith(it.root.trimEnd('/') + "/") }.maxByOrNull { it.root.length } }
  return ofRow ?: own
}

/** The repositories that thread can choose to commit in: its [own], also when it is clean, and each of [others] with something uncommitted. */
fun choicesBesideOwn(own: Repo, others: List<RepoChanges>): List<Repo> = listOf(own) + commitChoices(others)

/**
 * What the commit area says when [target] is the repository of a submodule that has changes of its own: a commit
 * of [target] never commits inside the submodule, and the pointer that it records is only right after the
 * submodule was committed. Null when no submodule of [target] has changes.
 */
fun submoduleFirstNote(target: Repo, all: List<RepoChanges>): String? {
  val inside = all.firstOrNull { it.repo.kind == RepoKind.SUBMODULE && it.repo.parent == target.root && it.changes?.files?.any { file -> !file.committed } == true } ?: return null
  return "${inside.repo.root.removePrefix(target.root).trim('/')} has its own changes: commit it first, then ${j3.repos.folderName(target.root)}."
}

/**
 * The files a commit of the repository [target] takes: its own listed files, and each moved pointer that is still
 * ticked ([pointersOff] has the paths that are not). What is changed inside a submodule is never among them.
 */
fun repoSelection(target: RepoChanges, pointersOff: Set<String>): CommitSelection {
  val own = commitSelection(target.changes)
  if (own.refusal != null) return own
  return own.copy(tracked = own.tracked + target.pointers.map { it.path }.filter { it !in pointersOff })
}
