package j3.ui.right

import j3.repos.Repo
import j3.ui.chat.Names
import j3.ui.chat.folderNames
import j3.ui.chat.ignoredNames
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/** How many files of a folder are listed at most. Several folders share it. */
const val FILES_LIMIT = 20_000

/**
 * The files of one folder as they were read. Nothing in it is of a thread. [paths] are the files that are on the
 * disk, [ignored] what git ignores, [links] the links among the paths with where each leads. [notes] and [repos] are
 * the repositories in the folder ([ReposRead], [byRepository]). [cutAt] is the count at which the list was cut; null for a whole one.
 * [empty] are the empty folders on the disk ([emptyFolders]).
 */
data class FolderList(
  val folder: String, val paths: List<String>, val ignored: List<String>, val links: Map<String, String>,
  val notes: Map<String, String>, val repos: List<Pair<String, String>>, val inRepository: Boolean, val cutAt: Int?,
  val empty: List<String> = emptyList(),
  /** The paths, from the top, that git does not track, in the repositories of [tagged]. */
  val untracked: Set<String> = emptySet(),
  /** The repositories (from the top; "" for the top) whose list said what git tracks. Under another, nothing is known. */
  val tagged: Set<String> = emptySet(),
  /** Whether the top itself has `.git`. */
  val topRepository: Boolean = false,
  /** The files that git tracks but that are gone from the disk: they have no row, but their folder is tracked. */
  val gone: Set<String> = emptySet(),
)

/** The paths of [gone] that git tracks: one that git listed as untracked and that went before the disk was looked at is no tracked file. */
fun goneTracked(gone: Collection<String>, untracked: Set<String>): Set<String> = gone.filterTo(HashSet()) { it !in untracked }

/**
 * The tracked state of the row at [path] ([folder] for a folder) in [list]. A file: yes when git lists it in the index,
 * no when it is untracked. A folder: yes when one of its listed files of its own repository is in the index; no only
 * when the list is whole and all of them are untracked. Not known for a list that was walked, cut before the row, or
 * not read, and for a row in no repository; and when the last read of the list [failed], as its rows are older.
 */
fun trackedOf(list: FolderList?, path: String, folder: Boolean, failed: Boolean = false): Known {
  if (list == null || failed) return Known.UNKNOWN
  val repos = list.repos.map { it.first }
  val repo = repositoryFor(path, repos, list.topRepository) ?: return Known.UNKNOWN
  if (repo !in list.tagged) return Known.UNKNOWN
  // Only what the list names, after its cut: a path that it left out is not known.
  if (!folder) return when {
    path !in list.paths -> Known.UNKNOWN
    path in list.untracked -> Known.NO
    else -> Known.YES
  }
  // A tracked file that is gone from the disk still makes its folder tracked.
  val under = (list.paths + list.gone).filter { (path.isEmpty() || it.startsWith("$path/")) && repositoryFor(it, repos, list.topRepository) == repo }
  return when {
    under.any { it !in list.untracked } -> Known.YES
    under.isEmpty() || list.cutAt != null -> Known.UNKNOWN
    else -> Known.NO
  }
}

/** How a read of a folder ended. A folder with no git is listed by a walk: that is no failure. */
sealed interface FolderRead {
  data class Listed(val list: FolderList) : FolderRead
  data class Failed(val reason: String) : FolderRead
}

/** Git did not answer for a repository of the folder. */
private class GitSaidNothing : Exception() {
  override fun fillInStackTrace(): Throwable = this
}

/**
 * Reads [folder] with the repositories [repos] of its place: its files, what git ignores, the links, and its
 * repositories with their branches, each asked once. A git command that fails or takes too long makes the whole read
 * a failure: a list without the files of one repository would look like files that are gone. A
 * [j3.projects.broadFolder] of [home] lists nothing. Runs git and reads the
 * disk: not for the UI thread.
 */
internal fun readFolderList(folder: String, repos: List<Repo>, limit: Int = FILES_LIMIT, home: String = System.getProperty("user.home")): FolderRead {
  // A folder at or above the home folder, or a whole disk, lists no files: also none of the repositories in it.
  if (j3.projects.broadFolder(folder, home) != null) return FolderRead.Listed(FolderList(folder, emptyList(), emptyList(), emptyMap(), emptyMap(), emptyList(), inRepository = false, cutAt = null))
  val top = Path.of(folder)
  val below = reposBelow(folder, repos)
  var cut = false
  /** The untracked paths of each repository below, by the real path that git read; null when not known. */
  val untrackedIn = HashMap<String, Set<String>?>()
  fun real(path: String): String? = try { Path.of(path).toRealPath().toString() } catch (_: IOException) { null }
  fun names(names: Names): List<String> = when (names) {
    is Names.Found -> names.paths.also { if (names.cut) cut = true }
    Names.Failed -> throw GitSaidNothing()
  }
  try {
    // A repository inside the folder has its files listed by itself: git names a submodule in its parent as one entry.
    // Each is checked before it is read, and git runs in the real path that was checked: see [readRepos].
    val read = readRepos(
      real(folder), below, { real(it) },
      note = { at, repo ->
        val branch = if (!repo.initialised) null else j3.git.showGit(at, "symbolic-ref", "--short", "-q", "HEAD", folder = folder).takeIf { it.ok }?.output?.takeIf { it.isNotEmpty() }
        val head = if (!repo.initialised || branch != null) null else j3.git.showGit(at, "rev-parse", "--short", "HEAD", folder = folder).takeIf { it.ok }?.output?.takeIf { it.isNotEmpty() }
        branchNote(repo.initialised, branch, head)
      },
      files = { at -> folderNames(Path.of(at), limit, home = home, tagged = true).also { untrackedIn[at] = (it as? Names.Found)?.untracked }.let(::names) },
    )
    val all = below.map { it.second }
    val topNames = folderNames(top, limit, home = home, tagged = true)
    val topRepository = Files.exists(top.resolve(".git"))
    val named = withoutBlocked(withRepoFiles(names(topNames), read.files), read.blocked)
    // What git tracks is known only for a repository whose list was tagged; a walk knows nothing of it.
    val untracked = HashSet<String>()
    val tagged = HashSet<String>()
    if (topRepository) (topNames as? Names.Found)?.untracked?.let { tagged += ""; untracked += it }
    for ((at, repo) in below) {
      if (at.isEmpty() || at in read.blocked) continue
      real(repo.root)?.let { untrackedIn[it] }?.let { set -> tagged += at; for (path in set) untracked += "$at/$path" }
    }
    // git lists a tracked file also when it is gone. What was just read is asked about once, for that and for the links.
    val look = lookAtPaths(top, named)
    val there = if (look.gone.isEmpty()) named else named.filter { it !in look.gone }
    val ignored = (ignoredNames(top, IGNORED_LIMIT, home) as? Names.Found ?: throw GitSaidNothing()).paths
    val shown = withoutBlocked(ignored, read.blocked)
    return FolderRead.Listed(FolderList(
      folder, there.take(limit), shown, look.links, read.notes, below.map { (at, repo) -> at to j3.repos.repoLabel(repo, all) },
      inRepository = topRepository || below.isNotEmpty(), cutAt = limit.takeIf { cut || there.size > limit },
      // Git lists no empty folder: they are read from the disk. A repository that is not read is not looked into.
      empty = emptyFolders(top, there, ignored, read.blocked.mapTo(HashSet()) { it.trimEnd('/') }, repositories = read.notes.keys),
      // Only the untracked paths of the list as it is kept, after its cut.
      untracked = there.take(limit).toHashSet().let { kept -> untracked.filterTo(HashSet()) { it in kept } }, tagged = tagged, topRepository = topRepository,
      // Read against git's untracked paths before the cut: a new file that went meanwhile is not tracked.
      gone = goneTracked(look.gone, untracked),
    ))
  }
  catch (_: GitSaidNothing) {
    return FolderRead.Failed(NOT_READ)
  }
}

/** How many entries of what git ignores are listed. */
private const val IGNORED_LIMIT = 2_000

private const val NOT_READ = "The files could not be read."

/** What is said of a list that failed while the rows of [readAt], in epoch milliseconds, stay; null when there are no rows. */
fun failedLine(readAt: Long?): String {
  if (readAt == null) return NOT_READ
  val at = java.time.Instant.ofEpochMilli(readAt).atZone(java.time.ZoneId.systemDefault())
  return "$NOT_READ You see them as they were at ${at.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))}."
}

/** The line under the tree: what was [said], else that the list [failed], else that it was [cutAt]. [of] names the folder when several are shown. */
fun filesLine(said: String, failed: String?, cutAt: Int?, of: String? = null): String = when {
  said.isNotEmpty() -> said
  failed != null -> failed
  cutAt != null -> "Showing the first ${"%,d".format(java.util.Locale.ENGLISH, cutAt)} files${of?.let { " of $it" }.orEmpty()}."
  else -> ""
}

/** Keep the one file the user requested visible even when another repository fills the list. */
internal fun FolderList.withLocatedFile(path: String): FolderList {
  if (path in paths || path in ignored || path in gone || touchesGit(path)) return this
  if (notes.any { (prefix, note) -> note == LEADS_ELSEWHERE && path.startsWith("$prefix/") }) return this
  val files = paths.filterNot { path.startsWith(it.trimEnd('/') + "/") }
  return copy(paths = files + path)
}

internal fun locateFile(root: Path, path: String): FolderFile? {
  if (j3.projects.broadFolder(root.toString(), System.getProperty("user.home")) != null) return null
  return insideFolder(root, path)?.takeIf { !touchesGit(it.relative) && Files.isRegularFile(it.file) }
}
