package j3.code

/**
 * The files a worktree may take from its main checkout's index instead of parsing them itself (ruling 10): those
 * whose git blob id is the same in both and that are clean in both. [base] and [own] are path to blob id of the
 * tracked files, [baseDirty] and [ownDirty] the paths git reports as changed or untracked.
 */
fun sharedWithBase(base: Map<String, String>, baseDirty: Set<String>, own: Map<String, String>, ownDirty: Set<String>): Set<String> {
  val shared = HashSet<String>()
  for ((path, blob) in own) {
    if (path in ownDirty || path in baseDirty) continue
    if (base[path] == blob) shared += path
  }
  return shared
}

/**
 * A worktree's index: its [own] files (those that differ from the main checkout), and the [shared] ones answered from
 * the main checkout's index [base]. Every result is given in the worktree's own [root]; a file that is neither the
 * worktree's own nor shared does not exist here, whatever the base holds. Configuration files and vendored packages
 * are read from the worktree's folder only.
 */
class OverlayIndex(override val root: String, val base: RepoIndex, val own: RepoIndex, val shared: Set<String>) : IndexView {
  private fun fromBase(relative: String): Boolean = relative in shared && own.file(relative) == null

  override fun file(relative: String): FileSymbols? = own.file(relative) ?: if (relative in shared) base.file(relative) else null

  override fun named(name: String): List<Target> = merged(own.named(name), base.named(name))

  override fun namedAnyCase(name: String): List<Target> = merged(own.namedAnyCase(name), base.namedAnyCase(name))

  /** The names of both; one that only a hidden file of the base declares answers with nothing. */
  override fun names(): Collection<String> = HashSet<String>(own.names()).also { it += base.names() }

  private fun merged(ofOwn: List<Target>, ofBase: List<Target>): List<Target> {
    val mine = ofOwn.map { if (it.root == root) it else Target(root, it.relative, it.decl) }
    val theirs = ofBase.filter { fromBase(it.relative) }.map { Target(root, it.relative, it.decl) }
    if (theirs.isEmpty()) return mine
    return (mine + theirs).sortedWith(compareBy({ it.relative }, { it.decl.start }))
  }

  override fun paths(): Collection<String> = own.paths() + shared.filter { fromBase(it) && base.file(it) != null }

  override fun inFolder(folder: String): Collection<String> =
    (own.inFolder(folder) + base.inFolder(folder).filter { fromBase(it) }).sorted()

  override fun read(relative: String): String? = own.read(relative)

  override fun list(folder: String): List<String> = own.list(folder)

  override fun find(fileName: String): List<String> = own.find(fileName)

  override fun vendored(relative: String): FileSymbols? = own.vendored(relative)

  override val mainCheckout: String get() = base.root
}
