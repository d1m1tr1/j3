package j3.changes

import j3.git.GitUnavailable
import j3.git.showGit
import j3.repos.Repo

private val COMMIT_ID = Regex("[0-9a-f]{7,64}")

/**
 * What is uncommitted in each initialised repository of [repos], one repository after another, in their order.
 * No more than [max] are read: each one after that is said to be not read. For each repository: its own files
 * ([ChangesReader.readUncommitted]), the branch it is on or else its commit, and its submodules that are at another
 * commit than the recorded one, as pointers ([withPointers]). What is changed inside a submodule is read for the
 * submodule alone. Reading only, with git: not for the UI thread.
 */
internal fun readRepoChanges(
  repos: List<Repo>, reader: ChangesReader, showJunk: Boolean = false, max: Int = REPOS_READ_MAX, environment: Map<String, String> = emptyMap(),
): List<RepoChanges> {
  val wanted = repos.filter { it.initialised }
  return wanted.mapIndexed { index, repo ->
    if (index >= max) return@mapIndexed RepoChanges(repo, null, null, notRead = true)
    val changes = try {
      reader.readUncommitted(repo.root, showJunk)
    }
    catch (e: InterruptedException) {
      throw e
    }
    catch (_: Exception) {
      ThreadChanges(emptyList(), "The changes of this repository could not be read.")
    }
    val branch = reader.branchOf(repo.root)
    val head = if (branch != null) null else reader.head(repo.root)?.take(7)
    // Every submodule that is known, also one that is not initialised: its path is a pointer of its repository, and no file.
    withPointers(RepoChanges(repo, branch, changes, head = head), repos) { path -> pointerIds(repo, path, reader, environment) }
  }
}

/**
 * The commit that the repository [repo] records for its submodule at [path], and the commit the submodule is at;
 * null when either cannot be read. Reading only, with git: not for the UI thread.
 */
internal fun pointerIds(repo: Repo, path: String, reader: ChangesReader, environment: Map<String, String> = emptyMap()): Pair<String, String>? = try {
  // The path is part of one word that begins with HEAD.
  val from = showGit(repo.root, "rev-parse", "--verify", "--quiet", "HEAD:$path", extraEnvironment = environment, folder = repo.project).takeIf { it.ok }?.output?.takeIf { COMMIT_ID.matches(it) }
  val to = reader.head("${repo.root.trimEnd('/')}/$path")
  if (from != null && to != null) from to to else null
}
catch (_: GitUnavailable) {
  null
}
