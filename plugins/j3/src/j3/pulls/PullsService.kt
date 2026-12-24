package j3.pulls

import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * The Pull requests window's reading of `gh` for the project in front: off the UI thread, in the project's folder,
 * at most once a minute for a project and a choice ([pullsDue]), whatever asks. What was read last is kept and shown
 * meanwhile. Nothing here writes to GitHub: `gh pr list` only.
 */
@Service(Service.Level.PROJECT)
class PullsService(@Suppress("unused") private val project: Project, private val scope: CoroutineScope) {
  private val _view = MutableStateFlow<PullsView>(PullsView.Waiting)

  /** What the window shows now. */
  val view: StateFlow<PullsView> = _view

  /** `Mine` is picked: only the user's own pull requests, as `gh` knows the user (`--author @me`). */
  val mine = MutableStateFlow(false)

  /** The project folder the view is of; null for none. */
  val folder: String? get() = wanted?.folder

  /** What the window is on now: its project and choice; null with no project. */
  @Volatile
  private var wanted: PullsAsk? = null

  /** Whether the window is shown: a read that would start while it is hidden does not start. */
  @Volatile
  var visible: Boolean = false

  /** When `gh` was last asked for a project, whatever the choice: once a minute for a project. */
  private val asked = ConcurrentHashMap<String, Long>()
  private val read = ConcurrentHashMap<PullsAsk, PullsView>()
  private val reading = Mutex()

  /** Whether this app works in a dev home: then the user's own `gh` is never run ([pullsGhPath]). */
  private val devHome = j3.dev.devHomeProblem(System.getProperty("j3.home"), System.getProperty("user.home")) == null

  /** Whether this app works in a dev home. */
  val inDevHome: Boolean get() = devHome

  @Volatile
  private var runner: GhRunner = runnerFor(null)

  private fun runnerFor(devGh: java.nio.file.Path?): GhRunner {
    val path = pullsGhPath(devHome, devGh) ?: return GhRunner()
    return GhRunner(loginEnv = { j3.agents.agentEnv() + ("PATH" to path) })
  }

  /** What the window is on and whether a view may be put up, changed and checked together: no answer of a left ask is shown. */
  private val shownLock = Any()

  /** The stand-in `gh` of a dev run; null for the user's own. */
  @Volatile
  internal var devGh: java.nio.file.Path? = null
    private set

  /** How many times a view was put up: a dev run waits for the one after its ask. */
  val shownCount = MutableStateFlow(0L)

  /**
   * Shows the pull requests of the project [folder] (null: no project in front) for the choice [mine] at this
   * moment. `gh` is asked only when a minute has passed since it was asked for the project, and only while the
   * window is on that project and choice and shown when the read would start. Meanwhile the window shows what was
   * read for that very project and choice, and nothing of another's. [branchThreads] gives the thread of a branch.
   */
  fun show(folder: String?, branchThreads: () -> Map<String, String>, branch: String? = null, now: () -> Long = System::currentTimeMillis) {
    if (folder == null) {
      synchronized(shownLock) {
        wanted = null
        put(PullsView.Waiting)
      }
      return
    }
    val ask = PullsAsk(folder, mine.value)
    synchronized(shownLock) {
      wanted = ask
      put(pullsMeanwhile(read[ask], askedLately = !pullsDue(asked[folder], now()) && read[ask] == null))
    }
    scope.launch(Dispatchers.IO) {
      reading.withLock {
        val at = now()
        val claim = pullsClaim(asked, folder, at, { pullsStillWanted(ask, wanted, visible) }) { slugOf(folder) } ?: return@withLock
        val slug = claim.slug
        // Where each branch thread's pull request stands before gh is asked: one written since is newer than this list.
        val generations = if (ask.mine) emptyMap() else branchThreads().values.associateWith { j3.sessions.ThreadSessions.getInstance().store.pullGeneration(it) }
        val result = slug?.let { runner.list(folder, it, ask.mine) }
        val view = pullsView(slug, result, ask.mine, branchThreads(), now(), branch)
        read[ask] = view
        // The threads on the branches of the open pull requests carry their chips. Of the whole list only, not of `Mine`.
        if (view is PullsView.Shown && !ask.mine && result is GhResult.Done) {
          val store = j3.sessions.ThreadSessions.getInstance().store
          val pulls = parsePulls(result.output, view.slug).orEmpty()
          val branches = branchThreads()
          val stored = branches.values.associateWith { store.get(it)?.pull }
          // Each written only while no write came since gh was asked: one a run stored meanwhile is newer than this list and stays.
          for ((id, ref) in threadPullsAfter(branches, stored, pulls, at, whole = pulls.size < LIST_LIMIT)) {
            // A thread that was not on a branch when gh was asked has no noted place: left for the next refresh.
            val noted = generations[id] ?: continue
            try { store.setPullIf(id, noted, pull = ref) } catch (_: Exception) {}
          }
        }
        // Still what the window is on: an answer for a project or a choice that was left is kept, not shown.
        synchronized(shownLock) { if (wanted == ask) put(view) }
      }
    }
  }

  /**
   * For a dev run: notes [view] as what `gh` just read for the project [folder] and the choice `Open`. The window then
   * shows it, and `gh` is not asked for a minute.
   */
  internal fun readForDev(folder: String, view: PullsView, now: Long = System.currentTimeMillis()) {
    read[PullsAsk(folder, false)] = view
    asked[folder] = now
  }

  private fun put(view: PullsView) {
    _view.value = view
    shownCount.value++
  }

  /** The open pull requests of the project [folder] as they were read last for the window; empty when none were. */
  fun openRows(folder: String): List<PullRow> = (read[PullsAsk(folder, false)] as? PullsView.Shown)?.rows.orEmpty()

  /** The repository and the open pull requests read for it, from one reading of the project [folder]; null when none was. */
  fun openRead(folder: String): Pair<String, List<PullRow>>? = (read[PullsAsk(folder, false)] as? PullsView.Shown)?.let { it.slug to it.rows }

  /** The `gh` j3 runs now: the user's own, or in a dev home this run's stand-in or none ([pullsGhPath]). */
  internal val gh: GhRunner get() = runner

  /**
   * The repository on github.com of the project [folder]: `origin`'s; in a dev home the one named in
   * `<j3 home>/fake-gh/slug` when there is that file ([shipSlug]), for a dev run that pushes to a local bare
   * repository. Outside a dev home that file is never read. Runs git: not for the UI thread.
   */
  fun slugOf(folder: String): String? = shipSlug(devHome, readDev = ::readDevSlug) { j3.git.originSlug(folder) }

  /** The repository of the very address a push goes to ([slugForPush]); the dev home's file as [slugOf] reads it. */
  fun slugForAddress(address: String): String? = slugForPush(devHome, ::readDevSlug, address)

  private fun readDevSlug(): String? = devSlug()

  /**
   * For a dev run only: `gh` is the program [gh] (a stand-in in the dev home), found on a `PATH` of its folder alone,
   * and nothing read before is kept. Refused outside the dev home: the real `gh` is never replaced for the user.
   */
  internal fun useForDev(gh: java.nio.file.Path): Boolean {
    if (j3.dev.devHomeProblem(System.getProperty("j3.home"), System.getProperty("user.home")) != null) return false
    if (!gh.startsWith(j3.J3Paths.home())) return false
    devGh = gh
    runner = runnerFor(gh)
    asked.clear()
    read.clear()
    return true
  }
}

/** What a dev run named as the repository of its project ([PullsService.slugOf]); null when it named none. */
private fun devSlug(): String? = try {
  j3.J3Paths.home().resolve("fake-gh").resolve(DEV_SLUG_FILE).toFile().takeIf { it.isFile && it.length() < 400 }?.readText()
}
catch (_: java.io.IOException) {
  null
}

/** [PullsService.slugOf] for a caller with no window. Runs git: not for the UI thread. */
internal fun githubSlug(folder: String): String? = shipSlug(inDevHome(), readDev = ::devSlug) { j3.git.originSlug(folder) }

/** The stand-in `gh` of a dev run in any window ([PullsService.useForDev]); null for the user's own. */
internal fun devGhNow(): java.nio.file.Path? =
  com.intellij.openapi.project.ProjectManager.getInstance().openProjects.firstNotNullOfOrNull { it.getServiceIfCreated(PullsService::class.java)?.devGh }
