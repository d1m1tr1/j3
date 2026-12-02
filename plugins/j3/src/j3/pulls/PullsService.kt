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
  @Volatile
  var folder: String? = null
    private set

  private val asked = ConcurrentHashMap<String, Long>()
  private val read = ConcurrentHashMap<String, PullsView>()
  private val reading = Mutex()

  @Volatile
  private var runner: GhRunner = GhRunner()

  /** How many times a view was put up: a dev run waits for the one after its ask. */
  val shownCount = MutableStateFlow(0L)

  /**
   * Shows the pull requests of the project [folder] (null: no project in front) for the choice [mine] at this
   * moment. `gh` is asked only when a minute has passed since it was asked for the same; else what was read last is
   * shown. [branchThreads] gives the thread of a branch, asked when the rows are made.
   */
  fun show(folder: String?, branchThreads: () -> Map<String, String>, branch: String? = null, now: () -> Long = System::currentTimeMillis) {
    this.folder = folder
    val mineNow = mine.value
    if (folder == null) {
      put(PullsView.Waiting)
      return
    }
    val key = "$folder\u0000$mineNow"
    read[key]?.let { put(it) }
    scope.launch(Dispatchers.IO) {
      reading.withLock {
        val at = now()
        if (!pullsDue(asked[key], at) && read[key] != null) return@withLock
        asked[key] = at
        val slug = j3.git.originSlug(folder)
        val result = slug?.let { runner.list(folder, it, mineNow) }
        val view = pullsView(slug, result, mineNow, branchThreads(), now(), branch)
        read[key] = view
        // Still what the window is on: an answer for a project or a choice that was left is kept, not shown.
        if (this@PullsService.folder == folder && mine.value == mineNow) put(view)
      }
    }
  }

  private fun put(view: PullsView) {
    _view.value = view
    shownCount.value++
  }

  /**
   * For a dev run only: `gh` is the program [gh] (a stand-in in the dev home), found on a `PATH` of its folder alone,
   * and nothing read before is kept. Refused outside the dev home: the real `gh` is never replaced for the user.
   */
  internal fun useForDev(gh: java.nio.file.Path): Boolean {
    if (j3.dev.devHomeProblem(System.getProperty("j3.home"), System.getProperty("user.home")) != null) return false
    if (!gh.startsWith(j3.J3Paths.home())) return false
    val folder = gh.parent.toString()
    runner = GhRunner(loginEnv = { j3.agents.agentEnv() + ("PATH" to folder) })
    asked.clear()
    read.clear()
    return true
  }
}
