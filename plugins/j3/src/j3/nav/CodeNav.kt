package j3.nav

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationActivationListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.IdeFrame
import com.intellij.util.concurrency.AppExecutorUtil
import j3.code.CodeIndexService
import j3.code.CodeRoot
import j3.code.GitFiles
import j3.code.IndexPhase
import j3.projects.J3Projects
import j3.sessions.ThreadSessions
import j3.threads.ThreadState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicReference

/**
 * The code index of the j3 window and what asks it. Its roots are the folders the window has attached
 * ([codeRoots], told by [j3.projects.RootAttacher] at every sync): nothing else is ever listed or read. Roots are
 * read on a bounded pool of their own, never on the thread that asks: a root is read for the first time when a tab
 * of a language j3 parses comes in front in it (and only while it is still the folder that was attached: what each
 * root was then is recorded at the sync that attached it, and another folder at its path is neither listed nor read), and again when a turn of a thread in it has ended, when the window
 * gets the focus, and at most every ten seconds while such a tab is in front and the application is active. Indexes are kept in memory only.
 * Counts are logged, never a name or a line of a file.
 */
@Service(Service.Level.PROJECT)
internal class CodeNav(private val project: Project, internal val scope: CoroutineScope) : Disposable {
  private val roots = AtomicReference<List<CodeRoot>>(emptyList())
  private val pool = AppExecutorUtil.createBoundedApplicationPoolExecutor("J3 Code Index", 2)

  /** What each root was when it was attached ([j3.code.rootIdentity]), by its path: a root is read only while it is that folder. */
  private val identities = java.util.concurrent.ConcurrentHashMap<String, j3.code.RootIdentity>()

  /** The roots that were found to be another folder than the one attached, until they are detached or found to be that folder again. */
  private val movedRoots: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
  private val movedListeners = java.util.concurrent.CopyOnWriteArrayList<(String) -> Unit>()

  val index = CodeIndexService({ roots.get() }, System::currentTimeMillis, pool, j3.code.KeptRootFiles(
    { identities[it] }, GitFiles(),
    moved = { root -> if (movedRoots.add(root)) for (listener in movedListeners) listener(root) },
    found = { root -> if (movedRoots.remove(root)) for (listener in movedListeners) listener(root) },
  ))
  val engine = NavEngine(index, { roots.get() })

  fun roots(): List<CodeRoot> = roots.get()

  init {
    // A turn that ended may have changed any file of its folder: the roots of that thread are read again.
    scope.launch(Dispatchers.Default) {
      val store = ThreadSessions.getInstance().store
      // Each thread as it was last seen: when it was last changed, and whether a turn ran. A turn that began and
      // ended between two looks is seen by the change (the time a turn began is taken away when it ends); a thread
      // seen for the first time when it rests counts as one whose turn has ended. A change of a resting thread that
      // was no turn reads its roots once more than was needed.
      val seen = HashMap<String, Pair<Long, Boolean>>()
      store.changes.collect { id ->
        val thread = store.get(id)
        if (thread == null) {
          seen.remove(id)
          return@collect
        }
        val now = thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING
        val before = seen.put(id, thread.updatedAt to now)
        val ended = !now && (before == null || before.second || before.first != thread.updatedAt)
        if (ended) {
          val folder = J3Projects.normalise(thread.projectPath)
          readAgain { root -> if (thread.worktreePath != null) root.threadId == id else root.threadId == null && root.project == folder }
        }
      }
    }
    // The user comes back from another program, where files may have been changed.
    ApplicationManager.getApplication().messageBus.connect(this).subscribe(ApplicationActivationListener.TOPIC, object : ApplicationActivationListener {
      override fun applicationActivated(ideFrame: IdeFrame) = readAgain { true }
    })
    // While a tab of a parsed language is in front its root is looked at again, not sooner than the index allows.
    val poll = FrontTabPoll({ ApplicationManager.getApplication().isActive }, ::frontFile, engine::tabShown)
    scope.launch(Dispatchers.Default) {
      while (true) {
        delay(FRONT_TAB_MS)
        poll.look()
      }
    }
  }

  private fun frontFile(): String? = try {
    if (project.isDisposed) null else FileEditorManager.getInstance(project).selectedFiles.firstOrNull()?.takeIf { it.isInLocalFileSystem && !it.isDirectory }?.path
  }
  catch (_: Exception) { null }

  /** The folders the window has attached now, as roots. Told off the UI thread. What is no root any more is dropped, and its reading ended. */
  fun attached(now: List<CodeRoot>) {
    val names = now.mapTo(HashSet()) { it.root }
    // A root that was detached is nobody's any more: attached again, it is the folder that is there then.
    identities.keys.retainAll(names)
    movedRoots.retainAll(names)
    for (root in names) if (!identities.containsKey(root)) j3.code.rootIdentity(j3.checkpoints.jdkFileSystem().getPath(root))?.let { identities.putIfAbsent(root, it) }
    if (roots.getAndSet(now) != now) {
      index.prune()
      project.getServiceIfCreated(PluginNav::class.java)?.rootsChanged()
    }
  }

  /** What the folder [folder] was when it was attached as a root; null for a folder that is no root. Reads what is kept in memory. */
  fun identityOf(folder: String): j3.code.RootIdentity? = identities[folder] ?: identities[folder.trimEnd('/')]

  /** Whether [root] was found to be another folder than the one that was attached. Reads what is kept in memory. */
  fun moved(root: String): Boolean = root in movedRoots

  /** [listener] is told, on the thread that found it, when a root was found to be another folder, or the attached one again; the returned function ends that. */
  fun onMoved(listener: (String) -> Unit): () -> Unit {
    movedListeners += listener
    return { movedListeners -= listener }
  }

  /** What [root] is at this moment ([rootNow]). Asks the disk: not for the UI thread. */
  fun rootNow(root: String): RootNow {
    val now = rootNow(root, roots.get(), identities[root]) { j3.code.sameRoot(j3.checkpoints.jdkFileSystem().getPath(root), it) }
    if (now == RootNow.MOVED && movedRoots.add(root) || now == RootNow.ATTACHED && movedRoots.remove(root)) for (listener in movedListeners) listener(root)
    return now
  }

  /** Reads again, at once, the roots [which] says yes to that were read before: a root nobody asked about yet is not read for this. */
  fun readAgain(which: (CodeRoot) -> Boolean) {
    for (root in roots.get()) if (which(root) && index.status(root.root).phase != IndexPhase.NONE) index.refresh(root.root, force = true)
  }

  override fun dispose() {
    val were = roots.getAndSet(emptyList())
    for (root in were) index.forget(root.root)
    pool.shutdownNow()
  }

  companion object {
    private const val FRONT_TAB_MS = 10_000L
    fun of(project: Project): CodeNav = project.service()
  }
}
