package j3.repos

/** What a repository is to its project: the project folder itself, a repository found in it, or a submodule of one of those. */
enum class RepoKind { SELF, SIBLING, SUBMODULE }

/**
 * A repository of a project. [root] is its folder and [project] the folder of the project. [name] is its path in
 * the project (`backend`, `backend/libs/proto`), and for [RepoKind.SELF] the name of the project folder. [parent]
 * is the root of the repository that a submodule belongs to. A submodule that is not [initialised] has no files
 * yet: it is listed, and never attached or read.
 */
data class Repo(val root: String, val project: String, val name: String, val kind: RepoKind, val parent: String? = null, val initialised: Boolean = true)

/** What a repository is called in a list of [all] repositories: `backend`, and for a submodule `backend › libs/proto`. */
fun repoLabel(repo: Repo, all: List<Repo>): String {
  val parent = repo.parent?.let { root -> all.firstOrNull { it.root == root } } ?: return repo.name
  return repoLabel(parent, all) + " › " + repo.root.removePrefix(parent.root).trim('/')
}

/** What a scan of a project found. [looked] counts the folders that were listed, and [capped] says the scan stopped at its cap. */
data class ScanResult(val repos: List<Repo>, val looked: Int, val capped: Boolean)

/** What the entry Rescan says under the pointer about a scan that stopped at its cap; null for a whole scan. */
fun scanNote(result: ScanResult): String? = if (result.capped) "Looked at ${result.looked} folders; some repositories may be missing" else null

/** The last part of a path. */
internal fun folderName(path: String): String = path.trimEnd('/').substringAfterLast('/').ifEmpty { path }
