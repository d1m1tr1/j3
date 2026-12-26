package j3.pulls

import j3.changes.REPOS_READ_MAX
import j3.repos.Repo
import j3.repos.RepoKind
import j3.repos.repoLabel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.text.MessageFormat
import java.util.ResourceBundle

private val words by lazy { ResourceBundle.getBundle("messages.J3Pulls") }

internal fun pullWords(key: String, vararg args: String): String = MessageFormat.format(words.getString(key), *args)

data class CompareChoice(val name: String, val slug: String, val url: String)

data class PullGroup(
  val root: String, val name: String, val slug: String?, val rows: List<PullRow> = emptyList(), val error: String? = null,
  val loading: Boolean = false, val deferred: Boolean = false, val submodule: Boolean = false, val uninitialised: Boolean = false,
)

internal fun PullsView.ownRead(): PullsView.Shown? = when (this) {
  is PullsView.Shown -> takeIf { own }
  is PullsView.Grouped -> groups.firstOrNull { it.root == folder && it.error == null && !it.loading && !it.deferred }?.let { group ->
    if (group.slug == null || readAt == null) null else PullsView.Shown(group.slug, group.rows, readAt, mine)
  }
  is PullsView.Failed, PullsView.Waiting -> null
}

/** Include a new checkout or a project inside a checkout with a GitHub origin. */
internal fun pullRepositories(folder: String, scan: List<Repo>?, projectSlug: () -> String? = { j3.git.originSlug(folder) }): List<Repo> {
  val repos = scan.orEmpty()
  val self = repos.firstOrNull { it.root == folder }
  if (self != null) return if (repos.first() == self) repos else listOf(self) + (repos - self)
  val git = Path.of(folder, ".git")
  if (Files.isSymbolicLink(git)) return repos
  if (!Files.exists(git, LinkOption.NOFOLLOW_LINKS) && projectSlug() == null) return repos
  return listOf(Repo(folder, folder, j3.repos.folderName(folder), RepoKind.SELF)) + repos
}

/** Serial reads share a clock across Open and Mine. Each choice keeps its own result. */
internal class PullReader {
  private val asked = HashMap<String, Long>()
  private data class Answer(val slug: String, val pulls: List<Pull>?, val problem: GhProblem?, val readAt: Long) {
    fun view(mine: Boolean, threads: Map<String, String>, branch: String?): PullsView {
      if (pulls != null) return PullsView.Shown(slug, pullRows(pulls, threads, readAt), readAt, mine)
      return pullsView(slug, GhResult.Problem(problem ?: GhProblem.Other(GH_UNREAD)), mine, threads, readAt, branch)
    }
  }

  private val cache = HashMap<Pair<String, Boolean>, Answer>()

  fun read(
    ask: PullsAsk, repos: List<Repo>, expanded: Set<String>, branch: String?, now: () -> Long, wanted: () -> Boolean,
    slugOf: (Repo) -> String?, list: (Repo, String) -> GhResult, threads: () -> Map<String, String>,
    prepareChips: () -> (List<Pull>, Long) -> Unit, progress: (PullsView) -> Unit,
  ): PullsView {
    val seen = HashSet<String>()
    var automatic = 0
    val groups = mutableListOf<PullGroup>()
    val sources = mutableMapOf<String, Repo>()
    for (repo in repos) {
      if (!wanted()) return PullsView.Waiting
      val slug = if (repo.initialised) slugOf(repo) else null
      if (slug != null && !seen.add(slug.lowercase())) continue
      val sub = repo.kind == RepoKind.SUBMODULE
      val deferred = slug != null && (sub || automatic++ >= REPOS_READ_MAX) && repo.root !in expanded
      groups += PullGroup(repo.root, shown(repoLabel(repo, repos), 200), slug, loading = slug != null && !deferred,
                          deferred = deferred, submodule = sub, uninitialised = !repo.initialised)
      sources[repo.root] = repo
    }
    val multiple = repos.size > 1
    if (groups.none { it.slug != null || it.uninitialised }) {
      if (!multiple) return pullsView(null, null, ask.mine, emptyMap(), now())
      return PullsView.Failed(pullWords("none.sentence", repos.size.toString()), GhProblem.NotThisRepository, multiple = true)
    }

    var readAt: Long? = null
    fun grouped() = PullsView.Grouped(ask.folder, groups.toList(), readAt, ask.mine)
    for ((index, group) in groups.withIndex()) {
      val slug = group.slug ?: continue
      if (group.deferred) continue
      val repo = sources.getValue(group.root)
      val own = repo.root == ask.folder
      val key = slug.lowercase()
      val choice = key to ask.mine
      if (!wanted()) return PullsView.Waiting
      if (pullsDue(asked[key], now())) {
        if (multiple) progress(grouped())
        val update = if (own && !ask.mine) prepareChips() else null
        if (!wanted()) return PullsView.Waiting
        val at = now()
        asked[key] = at
        val answer = when (val result = list(repo, slug)) {
          is GhResult.Done -> Answer(slug, parsePulls(result.output, slug), null, now())
          is GhResult.Problem -> Answer(slug, null, result.problem, now())
        }
        cache[choice] = answer
        if (update != null && answer.pulls != null) update(answer.pulls, at)
      }
      val view = cache[choice]?.let {
        readAt = maxOf(readAt ?: it.readAt, it.readAt)
        it.view(ask.mine, if (own) threads() else emptyMap(), branch.takeIf { own })
      } ?: pullsMeanwhile(null, true)
      when (view) {
        is PullsView.Shown -> {
          if (!multiple) return view.copy(own = own)
          groups[index] = group.copy(rows = view.rows, loading = false)
        }
        is PullsView.Failed -> {
          if (!multiple) return view
          if (view.problem == GhProblem.NotSignedIn) return view.copy(multiple = true)
          if (view.problem == GhProblem.NotInstalled) {
            val choices = groups.mapNotNull { item ->
              val address = item.slug ?: return@mapNotNull null
              pullsCompareUrl(address, branch.takeIf { item.root == ask.folder })?.let { CompareChoice(item.name, address, it) }
            }
            return view.copy(compare = null, multiple = true, choices = choices)
          }
          groups[index] = group.copy(error = view.sentence, loading = false)
        }
        PullsView.Waiting, is PullsView.Grouped -> return view
      }
    }
    return grouped()
  }
}
