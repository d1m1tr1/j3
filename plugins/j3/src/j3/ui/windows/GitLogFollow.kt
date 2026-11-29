package j3.ui.windows

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ex.ToolWindowEx
import com.intellij.vcs.log.VcsLogFilterCollection
import com.intellij.vcs.log.data.roots
import com.intellij.vcs.log.impl.VcsProjectLog
import com.intellij.vcs.log.visible.filters.VcsLogFilterObject
import com.intellij.vcs.log.visible.filters.with
import com.intellij.vcs.log.visible.filters.without
import j3.projects.J3Projects
import j3.projects.RootAttacher
import j3.repos.Place
import j3.repos.RepoService
import j3.repos.placeOf
import j3.repos.placeTitle
import j3.repos.scanNote
import j3.sessions.ThreadSessions
import j3.threads.Scratch
import j3.threads.ThreadState
import j3.ui.J3Palette
import j3.ui.ThreadsController
import j3.ui.panel.ThreadPanelController
import j3.ui.projectColor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val LOG = logger<GitLogFollow>()

/** What the Git log is to show: worked out off the UI thread, and set on it. */
internal data class LogView(val place: Place, val title: String, val roots: Set<String>, val branches: List<String>)

/**
 * Makes the platform's Git log follow where the user is: the thread in front, else the project of the filter, else
 * all projects. It sets the root filter and the branch filter of the main log, and only when what it wants differs
 * from what it last set. Every other filter of the log is the user's, and stays.
 */
@Service(Service.Level.PROJECT)
internal class GitLogFollow(private val project: Project, private val scope: CoroutineScope) {
  /** The switch All projects: every project is shown, and the place stays. */
  val allProjects = MutableStateFlow(false)

  /** The switch Show thread branches: the worktrees of the other threads are shown too. */
  val threadBranches = MutableStateFlow(false)

  /** What the chooser has ticked, with the key of the place it was ticked for ([placeKey]): a pick holds for that place alone. Null when nothing was chosen. */
  private val picked = java.util.concurrent.atomic.AtomicReference<Pair<String, Set<String>>?>(null)

  /** Whether the thread with this id has no project, as the file system said once. */
  private val scratchOf = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

  private val _view = MutableStateFlow<LogView?>(null)

  /** What the log is to show now; null before it was first worked out. */
  val view: StateFlow<LogView?> = _view

  /** The roots that were last asked of the log, the roots the log had then, and the branches that were asked for. */
  private var setRoots: Set<String>? = null
  private var knownThen: Set<String>? = null
  private var askedBranches: List<String>? = null

  /** The branches of the branch filter that j3 itself put on the log; empty when the filter is the user's, or there is none. */
  private var installedBranches: List<String> = emptyList()
  private var looks = 0L
  private val started = java.util.concurrent.atomic.AtomicBoolean()

  /** Follows from now on. What changes is looked at twice a second, in memory; the log is touched only when the answer is another. */
  fun start() {
    if (!started.compareAndSet(false, true)) return
    scope.launch(Dispatchers.Default) {
      while (true) {
        try {
          val next = work()
          if (next != _view.value) {
            _view.value = next
            com.intellij.ide.ActivityTracker.getInstance().inc()
          }
          // Also now and then with nothing new: the log may have got another root since, which the filter must leave out.
          if (next.roots != setRoots || next.branches != askedBranches || looks++ % KNOWN_ROOTS_EVERY == 0L) withContext(Dispatchers.EDT) { apply(next) }
        }
        catch (e: kotlinx.coroutines.CancellationException) {
          throw e
        }
        catch (e: Exception) {
          LOG.warn("j3 git log: could not follow: ${e.javaClass.simpleName}")
        }
        delay(LOOK_EVERY_MS)
      }
    }
  }

  /** Works out the view from what is kept in memory. One question to the file system: whether the thread in front has a project. */
  private fun work(): LogView {
    val sessions = ThreadSessions.getInstance()
    val repos = RepoService.getInstance()
    val frontId = project.service<ThreadPanelController>().visible.value
    val front = frontId?.let { sessions.store.get(it) }
    val filter = project.service<ThreadsController>().projectFilter.value
    val attached = project.service<RootAttacher>().attached()
    val all = repos.lists()
    val place = placeOf(front, filter, all, repos.worktreeRepos.value, attached, scratch = front != null && scratchOf.computeIfAbsent(front.id) { Scratch.isScratch(front.projectPath) })
    // A pick of another place does not hold here, and is dropped.
    val pick = picked.get()?.takeIf { it.first == placeKey(place) }?.second
    // The worktrees of the threads that are attached, each with its project.
    val worktrees = sessions.store.list().filter { it.state != ThreadState.SETTLED }.mapNotNull { thread -> thread.worktreePath?.let { J3Projects.normalise(it) to thread.projectPath } }.toMap()
    val roots = logRoots(place, allProjects.value, pick, threadBranches.value, attached, all, worktrees)
    val base = project.service<ThreadPanelController>().state.value?.takeIf { it.threadId == frontId }?.branchBase
    val branches = if (allProjects.value || threadBranches.value) emptyList() else logBranches(place, front?.branch, base)
    return LogView(place, placeTitle(place, front?.branch.takeIf { place is Place.Thread }), roots, branches)
  }

  /**
   * Sets the roots and the branches of [next] on the main log. Nothing is set while the log is not there, or does
   * not know one of the roots yet: the next look tries again.
   */
  private fun apply(next: LogView) {
    val ui = mainLog() ?: return
    watch(ui)
    disown(ui)
    val known = ui.logData.roots.associateBy { J3Projects.normalise(it.path) }
    if (next.roots.isEmpty() || !known.keys.containsAll(next.roots)) return
    // The platform's own column of root names: on while more than one repository is shown, so a row says more than a colour.
    val names = rootNamesShown(next.roots)
    val shows = com.intellij.vcs.log.impl.CommonUiProperties.SHOW_ROOT_NAMES
    if (rootNamesDue(namesFor?.second, next.roots, namesFor?.first?.get() === ui)) {
      if (ui.properties.exists(shows) && ui.properties.get(shows) != names) ui.properties.set(shows, names)
      namesFor = java.lang.ref.WeakReference(ui) to next.roots
    }
    // Nothing is new: the same roots are wanted of a log with the same roots, and the same branches.
    if (next.roots == setRoots && known.keys == knownThen && next.branches == askedBranches) return
    val before = ui.filterUi.filters
    var filters = before
    // The root filter is touched when other roots are wanted, or the log has other roots: a root filter that the
    // user changed by hand meanwhile stays until then.
    if (next.roots != setRoots || known.keys != knownThen) {
      filters = filters.without(VcsLogFilterCollection.ROOT_FILTER)
      // Every root of the log: no filter says the same, and the log draws no chip for it.
      rootFilterFor(next.roots, known.keys)?.let { wanted -> filters = filters.with(VcsLogFilterObject.fromRoots(wanted.mapNotNull { known[it] })) }
    }
    val branch = branchFilterAfter(filters.get(VcsLogFilterCollection.BRANCH_FILTER)?.textPresentation?.toList().orEmpty(), installedBranches, next.branches)
    branch.set?.let { wanted ->
      filters = filters.without(VcsLogFilterCollection.BRANCH_FILTER)
      if (wanted.isNotEmpty()) filters = filters.with(VcsLogFilterObject.fromBranches(wanted))
    }
    installedBranches = branch.installed
    if (filters != before) {
      applying = true
      try {
        ui.filterUi.setFilters(filters)
      }
      finally {
        applying = false
      }
    }
    setRoots = next.roots
    knownThen = known.keys.toSet()
    askedBranches = next.branches
    LOG.info("j3 git log: ${next.roots.size} of ${known.size} roots shown, ${next.branches.size} branches in the filter")
  }

  /**
   * The main log of the window; null until the Git log window was opened once. It is found in the window: the
   * `mainUi` of [VcsProjectLog] is read once, when the log service is made, and stays null, and to ask the service
   * to run something in the main log brings the window up.
   */
  private fun mainLog(): com.intellij.vcs.log.ui.MainVcsLogUi? =
    com.intellij.vcs.log.impl.VcsLogContentUtil.findLogUi(project, com.intellij.vcs.log.ui.MainVcsLogUi::class.java, false) { it.id == com.intellij.vcs.log.impl.VcsLogManager.MAIN_LOG_ID }

  /** The log and the roots that the names of the repositories were last set for. */
  private var namesFor: Pair<java.lang.ref.WeakReference<com.intellij.vcs.log.ui.MainVcsLogUi>, Set<String>>? = null

  /** True while j3 itself sets the filters of the log: a change then is not the user's. */
  private var applying = false
  private var watched: java.lang.ref.WeakReference<com.intellij.vcs.log.ui.MainVcsLogUi>? = null

  /** The branch filter is j3's no more once the log has another: the user changed it, and a filter the user sets later is the user's, whatever it names. */
  private fun disown(ui: com.intellij.vcs.log.ui.MainVcsLogUi) {
    if (installedBranches.isEmpty()) return
    val now = ui.filterUi.filters.get(VcsLogFilterCollection.BRANCH_FILTER)?.textPresentation?.toList().orEmpty()
    if (now != installedBranches) installedBranches = emptyList()
  }

  /** Hears every change of the filters of [ui], once for each log: a change that j3 did not make is looked at at once. */
  private fun watch(ui: com.intellij.vcs.log.ui.MainVcsLogUi) {
    if (watched?.get() === ui) return
    watched = java.lang.ref.WeakReference(ui)
    ui.filterUi.addFilterListener { if (!applying) disown(ui) }
  }

  /** Ticks or unticks [root] in the chooser. */
  fun pick(root: String, on: Boolean) {
    val view = _view.value ?: return
    picked.set(placeKey(view.place) to pickedAfter(view.roots, root, on))
  }

  /** Scans the folders of the place again for repositories, off the UI thread. */
  fun rescan() {
    val projects = when (val place = _view.value?.place) {
      is Place.Thread -> listOfNotNull(place.project)
      is Place.Project -> listOf(place.project)
      else -> RepoService.getInstance().repos.value.keys.toList()
    }
    for (folder in projects) RepoService.getInstance().rescan(folder)
  }

  /** What Rescan says under the pointer: that it scans, and that a scan stopped at its cap. */
  fun rescanTip(): String {
    val capped = RepoService.getInstance().repos.value.values.firstNotNullOfOrNull { scanNote(it) }
    return listOfNotNull("Look for repositories in the project folders again", capped).joinToString(". ")
  }

  /** The rows of the chooser as they are now. */
  fun chooser(): List<ChooserRow> = chooserRows(RepoService.getInstance().lists(), _view.value?.roots.orEmpty(), project.service<RootAttacher>().attached())

  /** A line for whoever checks the log without looking at it. */
  fun describe(): String {
    val ui = mainLog()
    val filters = ui?.filterUi?.filters
    return "title='${_view.value?.title}' wanted=${_view.value?.roots?.map { j3.repos.folderName(it) }} branches=${_view.value?.branches} " +
           "logRoots=${ui?.logData?.roots?.size} rootFilter=${filters?.get(VcsLogFilterCollection.ROOT_FILTER)?.roots?.map { it.name }} " +
           "branchFilter=${filters?.get(VcsLogFilterCollection.BRANCH_FILTER)?.textPresentation} own=$installedBranches set=${setRoots?.size} " +
           "allProjects=${allProjects.value} threadBranches=${threadBranches.value} chooser=${chooser().map { row -> when (row) { is ChooserRow.Head -> "[${row.name}]"; is ChooserRow.Item -> "${"  ".repeat(row.indent)}${if (row.ticked) "✓" else if (row.enabled) "☐" else "–"} ${row.label}${row.note?.let { " ($it)" }.orEmpty()}" } }}"
  }

  /** Gives the Git log window its header: the place beside the title, the three icons, and Rescan under ⋮. */
  fun dress(window: ToolWindow) {
    (window as? ToolWindowEx)?.setTabActions(DimTitleAction { _view.value?.title })
    val manager = com.intellij.openapi.actionSystem.ActionManager.getInstance()
    window.setTitleActions(GIT_LOG_HEADER_IDS.mapNotNull { manager.getAction(it) })
    manager.getAction(GIT_LOG_RESCAN)?.let { window.setAdditionalGearActions(DefaultActionGroup(it)) }
    start()
  }

  private companion object {
    const val LOOK_EVERY_MS = 500L

    /** Every this many looks the log is asked which roots it has, also when nothing else is new. */
    const val KNOWN_ROOTS_EVERY = 6L
  }
}

const val GIT_LOG_ALL_PROJECTS = "j3.GitLog.AllProjects"
const val GIT_LOG_REPOSITORIES = "j3.GitLog.Repositories"
const val GIT_LOG_THREAD_BRANCHES = "j3.GitLog.ThreadBranches"
const val GIT_LOG_RESCAN = "j3.GitLog.Rescan"

/** The icons of the header of the Git log, in the order they are drawn. */
val GIT_LOG_HEADER_IDS: List<String> = listOf(GIT_LOG_ALL_PROJECTS, GIT_LOG_REPOSITORIES, GIT_LOG_THREAD_BRANCHES)

private fun follow(e: AnActionEvent): GitLogFollow? = e.project?.takeIf { j3.workspace.J3Workspace.isWorkspace(it) }?.service<GitLogFollow>()

/** The switch All projects of the header of the Git log. */
internal class GitLogAllProjectsAction : DumbAwareToggleAction("All Projects", "Show the commits of every project. The place stays as it is", AllIcons.Actions.GroupByModule) {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT
  override fun isSelected(e: AnActionEvent) = follow(e)?.allProjects?.value == true
  override fun setSelected(e: AnActionEvent, state: Boolean) {
    follow(e)?.allProjects?.value = state
  }
}

/** The switch Show thread branches of the header of the Git log. */
internal class GitLogThreadBranchesAction : DumbAwareToggleAction("Show Thread Branches", "Show the branches of the threads that are open, each in its worktree", AllIcons.Vcs.Branch) {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT
  override fun isSelected(e: AnActionEvent) = follow(e)?.threadBranches?.value == true
  override fun setSelected(e: AnActionEvent, state: Boolean) {
    follow(e)?.threadBranches?.value = state
  }
}

/** A dot in the colour of a project, as the thread list draws it. */
private fun projectDot(name: String): javax.swing.Icon = com.intellij.util.ui.ColorIcon(12, 8, J3Palette.projects[projectColor(name)].let { com.intellij.ui.JBColor(it.light, it.dark) }, true)

/** The chooser of repositories of the header of the Git log: boxes, in groups by project. */
internal class GitLogRepositoriesAction : DumbAwareAction("Repositories", "Choose the repositories whose commits are shown", AllIcons.Actions.ListFiles) {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  override fun update(e: AnActionEvent) {
    val rows = follow(e)?.chooser().orEmpty()
    e.presentation.isEnabled = rows.isNotEmpty()
    e.presentation.description = if (rows.isEmpty()) "Repositories: no project has a repository yet" else "Choose the repositories whose commits are shown"
  }

  override fun actionPerformed(e: AnActionEvent) {
    val follow = follow(e) ?: return
    val group = DefaultActionGroup()
    for (row in follow.chooser()) when (row) {
      is ChooserRow.Head -> {
        group.add(Separator.create())
        group.add(object : DumbAwareAction(row.name, null, projectDot(row.name)) {
          override fun getActionUpdateThread() = ActionUpdateThread.EDT
          override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = false
          }
          override fun actionPerformed(e: AnActionEvent) {}
        })
      }
      is ChooserRow.Item -> {
        val text = "    ".repeat(row.indent + 1) + row.label + (row.note?.let { "  ·  $it" }.orEmpty())
        if (row.enabled) group.add(object : DumbAwareToggleAction(text) {
          override fun getActionUpdateThread() = ActionUpdateThread.EDT
          override fun isSelected(e: AnActionEvent) = row.ticked
          override fun setSelected(e: AnActionEvent, state: Boolean) = follow.pick(row.root, state)
        })
        else group.add(object : DumbAwareAction(text) {
          override fun getActionUpdateThread() = ActionUpdateThread.EDT
          override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = false
          }
          override fun actionPerformed(e: AnActionEvent) {}
        })
      }
    }
    val popup = JBPopupFactory.getInstance().createActionGroupPopup("Repositories", group, e.dataContext, JBPopupFactory.ActionSelectionAid.SPEEDSEARCH, false)
    val under = e.inputEvent?.component
    if (under != null) popup.showUnderneathOf(under) else popup.showInBestPositionFor(e.dataContext)
  }
}

/** Rescan repositories, under ⋮ of the Git log. Its tooltip says when a scan stopped at its cap. */
internal class GitLogRescanAction : DumbAwareAction("Rescan Repositories") {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT
  override fun update(e: AnActionEvent) {
    e.presentation.description = follow(e)?.rescanTip()
  }
  override fun actionPerformed(e: AnActionEvent) {
    follow(e)?.rescan()
  }
}
