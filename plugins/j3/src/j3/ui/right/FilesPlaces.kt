package j3.ui.right

import j3.changes.FileChange
import j3.repos.Place
import j3.repos.Repo

/**
 * A folder whose files the Files window lists. [key] is what its choices are remembered under: the thread's id, or
 * `project:` and the project's folder. [threadId] is null for a project with no thread in front.
 */
data class FilesRoot(val key: String, val threadId: String?, val project: String, val name: String, val folder: String)

private fun lastName(path: String): String = path.trimEnd('/').substringAfterLast('/').ifEmpty { path }

/**
 * The folders the tree shows for [place]: the folder of the thread in front; else the folder of the project of
 * the filter; else one for each of [projects], the projects of j3 in their order. Folders of threads with no
 * project are not among them. [about] is the thread the windows are still about while a tab that is no conversation
 * is in front, a file or a diff of it: its folder stays, so that opening a file does not take the tree away. j3's
 * own workspace folder is never a root: a thread there is one without a project, and its folder is j3's.
 */
fun filesRoots(
  place: Place?, projects: List<String>, about: FilesRoot? = null,
  /** Whether a folder is j3's own workspace folder, or in it: never shown ([j3.threads.Scratch.isOwnFolder]). */
  ownFolder: (String) -> Boolean = { folder -> runCatching { j3.threads.Scratch.isOwnFolder(folder) }.getOrDefault(false) },
): List<FilesRoot> = when {
  place is Place.Thread -> listOf(FilesRoot(place.threadId, place.threadId, place.project ?: place.folder, lastName(place.project ?: place.folder), place.folder))
  about != null -> listOf(about)
  place is Place.Project -> listOf(projectRoot(place.project))
  place is Place.All -> projects.map { projectRoot(it) }
  else -> emptyList()
}.filterNot { ownFolder(it.folder) }

private fun projectRoot(project: String) = FilesRoot("project:$project", null, project, lastName(project), project)

/** What the row of a repository says after its name: its branch, `detached at 3f2a9c1`, or `not initialised`. Null when nothing is known. */
fun branchNote(initialised: Boolean, branch: String?, head: String?): String? = when {
  !initialised -> "not initialised"
  branch != null -> branch
  head != null -> "detached at $head"
  else -> null
}

/**
 * The repositories among [repos] that lie in [folder], each with its path from the folder (empty for the folder
 * itself), by path. Empty when there is one at most: a folder with one repository names none.
 */
fun reposBelow(folder: String, repos: List<Repo>): List<Pair<String, Repo>> {
  val top = folder.trimEnd('/')
  val below = repos.mapNotNull { repo ->
    when {
      repo.root == top -> "" to repo
      repo.root.startsWith("$top/") -> repo.root.substring(top.length + 1) to repo
      else -> null
    }
  }.sortedBy { it.first }
  return if (below.size > 1) below else emptyList()
}

private fun prefixed(nodes: List<FileNode>, prefix: String): List<FileNode> =
  if (prefix.isEmpty()) nodes else nodes.map { it.copy(path = "$prefix/${it.path}", children = prefixed(it.children, prefix)) }

/**
 * [paths] as a tree whose first level is the repository: each of [repos], a path from the root (empty for the root
 * itself) and what the repository is called, with the count of its files, and below it its files from its own
 * top. A file belongs to the deepest repository that holds it. A repository with no file is no row; a file of no
 * repository comes last, as it is.
 */
fun byRepository(
  paths: List<String>, changes: List<FileChange>, repos: List<Pair<String, String>>,
  /** The paths, from the root, that are links, with where each leads. */
  links: Map<String, String> = emptyMap(),
): List<FileNode> {
  val deepestFirst = repos.sortedByDescending { it.first.length }
  val held = LinkedHashMap<String, MutableList<String>>()
  val loose = ArrayList<String>()
  for (path in paths) {
    val home = deepestFirst.firstOrNull { (folder, _) -> folder.isEmpty() || path.startsWith("$folder/") }
    if (home == null) loose += path else held.getOrPut(home.first) { ArrayList() } += path.removePrefix(home.first).trimStart('/')
  }
  val rows = ArrayList<FileNode>()
  for ((folder, label) in repos.sortedBy { it.first }) {
    val files = held[folder] ?: continue
    val own = changes.mapNotNull { change ->
      when {
        folder.isEmpty() -> change
        change.path.startsWith("$folder/") -> change.copy(path = change.path.substring(folder.length + 1))
        else -> null
      }
    }
    val ownLinks = if (folder.isEmpty()) links else links.filterKeys { it.startsWith("$folder/") }.mapKeys { it.key.substring(folder.length + 1) }
    rows += FileNode(label, folder, folder = true, children = prefixed(fileTree(files, own, links = ownLinks), folder), note = files.size.toString())
  }
  return rows + fileTree(loose, changes, links = links)
}

/**
 * The changes of several repositories as changes of the one folder [root] that holds them: each list is of the
 * repository at the path it comes with, and its paths are from that repository's top. A repository that is not in
 * the folder is left out.
 */
fun underRoot(root: String, perRepo: List<Pair<String, List<FileChange>>>): List<FileChange> {
  val top = root.trimEnd('/')
  return perRepo.flatMap { (repo, changes) ->
    when {
      repo == top -> changes
      repo.startsWith("$top/") -> changes.map { it.copy(path = repo.substring(top.length + 1) + "/" + it.path) }
      else -> emptyList()
    }
  }
}

/**
 * The files of a root with those of the repositories inside it: [perRepo] are the files of each, by its path from
 * the root and from its own top. The root's own list names such a repository as one entry with nothing in it, as
 * git lists a submodule: that entry goes, and the repository's files stand in its place. So does the list of a
 * repository for one inside it, at any depth. No file is listed twice.
 */
fun withRepoFiles(rootPaths: List<String>, perRepo: List<Pair<String, List<String>>>): List<String> {
  if (perRepo.isEmpty()) return rootPaths
  val entries = perRepo.mapTo(HashSet()) { it.first }
  val all = java.util.TreeSet<String>()
  // git names a repository that it does not track with a slash at its end: it is that entry all the same.
  for (path in rootPaths) if (path.trimEnd('/') !in entries) all += path
  for ((at, files) in perRepo) for (file in files) if ("$at/${file.trimEnd('/')}" !in entries) all += "$at/$file"
  return all.toList()
}

/**
 * The repositories the tree knows of: those of [place]; and for [about], the thread whose tree stays while a file
 * of it is in front, those that were [remembered] for that thread when its conversation was last in front.
 */
fun placeRepos(place: Place?, about: FilesRoot?, remembered: Pair<String, List<Repo>>?): List<Repo> = when {
  place is Place.Thread -> place.repos
  about != null && remembered != null && remembered.first == about.threadId -> remembered.second
  else -> place?.repos.orEmpty()
}

/** How a repository below a folder is reached now, with the links on its path resolved. */
enum class Reach {
  /** It lies inside the folder: it is listed. */
  THERE,

  /** Its path leads out of the folder now: it is one row that says so, with nothing below it, and no git runs in it. */
  ELSEWHERE,

  /** It is gone, or it is below a repository that is not [THERE]: it is no row, and no git runs in it. */
  HIDDEN,
}

/** What the row of a repository says after its name when its path leads out of the folder. */
const val LEADS_ELSEWHERE = "now leads elsewhere"

/**
 * How each repository below a folder is reached. [folderReal] is the folder with its links resolved, null when it
 * cannot be resolved. [reals] are the repositories by their paths from the folder, each with its own folder
 * resolved the same way, null when it is not there. A repository is listed only while its real path lies inside
 * the real path of the folder: a folder on its path that became a link can lead anywhere.
 */
fun reaches(folderReal: String?, reals: List<Pair<String, String?>>): Map<String, Reach> {
  val top = folderReal?.trimEnd('/')
  val found = LinkedHashMap<String, Reach>()
  // The shortest path first: a repository is settled before those below it.
  for ((at, real) in reals.sortedBy { it.first.length }) {
    val below = found.any { (other, reach) -> reach != Reach.THERE && at.startsWith("$other/") }
    found[at] = when {
      top == null || real == null || below -> Reach.HIDDEN
      real.startsWith("$top/") -> Reach.THERE
      else -> Reach.ELSEWHERE
    }
  }
  return found
}

/**
 * What was read of the repositories below a folder: [notes], what the row of each says after its name, by its path
 * from the folder; [files], the files of each from its own top, empty for one that was not read; and [blocked],
 * the paths of those that are not [Reach.THERE].
 */
data class ReposRead(val notes: Map<String, String>, val files: List<Pair<String, List<String>>>, val blocked: Set<String>)

/**
 * Reads the repositories [below] a folder, each by its path from the folder; the folder itself, at the empty path,
 * is not among what is read here. [real] resolves the links of a path, [note] asks git what the row of a
 * repository says, and [files] lists a repository. Both are called only for a repository that [reaches] finds
 * [Reach.THERE], and with its real path, the one that was checked: never with the path that was remembered, which
 * can lead elsewhere by now. A repository that is not initialised is not listed.
 */
fun readRepos(
  folderReal: String?, below: List<Pair<String, Repo>>, real: (String) -> String?, note: (realRoot: String, repo: Repo) -> String?, files: (realRoot: String) -> List<String>,
): ReposRead {
  val inner = below.filter { it.first.isNotEmpty() }
  val reals = inner.associate { (at, repo) -> at to real(repo.root) }
  val reach = reaches(folderReal, inner.map { (at, _) -> at to reals[at] })
  val notes = LinkedHashMap<String, String>()
  val read = ArrayList<Pair<String, List<String>>>()
  for ((at, repo) in inner) {
    val there = reals[at]?.takeIf { reach[at] == Reach.THERE }
    if (reach[at] == Reach.ELSEWHERE) notes[at] = LEADS_ELSEWHERE
    if (there != null) note(there, repo)?.let { notes[at] = it }
    read += at to if (there != null && repo.initialised) files(there) else emptyList()
  }
  return ReposRead(notes, read, reach.filterValues { it != Reach.THERE }.keys)
}

/**
 * [paths] without those at or below one of [blocked], the repositories that are not read. A path of git's list
 * can end in `/`. Nothing stands in the tree below a repository that leads elsewhere, whatever list named it.
 */
fun withoutBlocked(paths: List<String>, blocked: Set<String>): List<String> =
  if (blocked.isEmpty()) paths else paths.filter { path -> blocked.none { path.trimEnd('/') == it || path.startsWith("$it/") } }
