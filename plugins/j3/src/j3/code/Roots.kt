package j3.code

/**
 * A folder that is indexed as one root: a repository of a [project], or the worktree of a thread ([threadId]) whose
 * repository's main checkout is [mainCheckout]. Paths are absolute, without a trailing slash.
 */
data class CodeRoot(val root: String, val project: String, val threadId: String?, val mainCheckout: String?)

/** The root that holds [path]: the deepest one, by whole folder names; null when the path lies in none. */
fun rootOf(path: String, roots: List<CodeRoot>): CodeRoot? {
  var best: CodeRoot? = null
  for (candidate in roots) {
    val holds = path == candidate.root || path.startsWith(candidate.root.trimEnd('/') + "/")
    if (holds && (best == null || candidate.root.length > best.root.length)) best = candidate
  }
  return best
}

/**
 * The roots a file of [root] resolves into, [root] itself first (ruling 10): the project's other repositories at
 * their main checkouts, except the main checkout of a worktree's own repository, and except those of which the same
 * thread has a worktree, which then stands in their place. Another thread's worktree and another project are never among them.
 */
fun viewsFor(root: CodeRoot, roots: List<CodeRoot>): List<CodeRoot> {
  val out = ArrayList<CodeRoot>()
  out += root
  val ofThread = if (root.threadId == null) emptyList()
  else roots.filter { it.threadId == root.threadId && it.project == root.project && it.root != root.root }
  val hidden = HashSet<String>()
  root.mainCheckout?.let { hidden += it }
  for (other in ofThread) other.mainCheckout?.let { hidden += it }
  out += ofThread
  out += roots.filter { it.threadId == null && it.project == root.project && it.root != root.root && it.root !in hidden }
  return out.distinctBy { it.root }
}
