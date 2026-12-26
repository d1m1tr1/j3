package j3.workspace

import com.intellij.ide.AppLifecycleListener
import com.intellij.ide.GeneralSettings
import com.intellij.ide.impl.ProjectUtil
import com.intellij.ide.ui.UISettings
import com.intellij.ide.impl.TrustedPathsSettings
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.vcs.log.impl.CommonUiProperties
import com.intellij.vcs.log.impl.VcsLogApplicationSettings
import j3.J3Paths
import j3.projects.RootAttacher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.nio.file.Files
import java.nio.file.Path

private val LOG = logger<J3Workspace>()

/**
 * Each workspace of j3 has a window of its own: a single internal project opened on an empty folder of the j3 home
 * ([j3.workspaces.folderOf]). The user's repositories are attached to it as version-control roots instead of being
 * opened as projects of their own.
 */
object J3Workspace {
  fun isWorkspace(project: Project): Boolean = workspaceIdOf(project) != null

  /** The id of the workspace whose window [project] is; null for a project that is no workspace's window. By the path alone. */
  fun workspaceIdOf(project: Project): String? {
    val base = project.basePath ?: return null
    val folder = runCatching { Path.of(base) }.getOrNull() ?: return null
    // A folder that is no workspace's by its name is not asked about further.
    if (j3.workspaces.idOfFolder(J3Paths.home(), folder) == null) return null
    // Asked of the store once for each window: the folder must be the very one the store opens for the id.
    return checked.computeIfAbsent(keyOf(folder)) { asked(folder) }.orElse(null)
  }

  private fun asked(folder: Path): java.util.Optional<String> =
    java.util.Optional.ofNullable(j3.workspaces.windowWorkspace(J3Paths.home(), folder) { id -> j3.workspaces.WorkspacesService.getInstance().store.folder(id) })

  /**
   * Asks the store about [folder] now, before its window opens, and keeps the answer: the window's own asks then read
   * nothing on the UI thread, and a folder opened again is asked again. Off the UI thread.
   */
  internal fun checkBeforeOpen(folder: Path) {
    checked[keyOf(folder)] = asked(folder)
  }

  /** One key for a folder however it was written: absolute, without `..`, links left as they are. */
  private fun keyOf(folder: Path): String =
    com.intellij.openapi.util.io.FileUtil.toSystemIndependentName(folder.toAbsolutePath().normalize().toString())

  /** What the store said of each window's folder ([workspaceIdOf]). */
  private val checked = java.util.concurrent.ConcurrentHashMap<String, java.util.Optional<String>>()

  /**
   * Opens the window of the workspace [id] and makes it the current one, or brings its window to the front when it
   * is open. With [replacing], that window is closed once the workspace's window is open.
   */
  fun openWorkspace(id: String, replacing: Project? = null) {
    service<J3WorkspaceOpener>().open(id, replacing)
  }
}

/** Opens the workspace when the app starts with nothing else to open. */
internal class J3WorkspaceStarter : AppLifecycleListener {
  override fun appFrameCreated(commandLineArgs: List<String>) {
    // Before anything j3 writes to its home: a home that another j3 holds shows a dialog, and the app quits.
    try {
      j3.threads.HomeGuard.ensureOwned()
    }
    catch (_: j3.threads.HomeInUseException) {
      return
    }
    // A folder on the command line means "open that instead", which dev runs rely on.
    if (commandLineArgs.any { !it.startsWith("-") }) return
    // j3 has one window on its own workspace. Without this the platform also brings back whatever folders were open
    // last time, and the user can end up looking at one of those instead, with no thread list in it.
    GeneralSettings.getInstance().isReopenLastProject = false
    // Rebased shows the git log as a tab in the editor area and opens it whenever a repository is attached. In j3 the
    // editor area belongs to threads and diffs, so the log goes back to its tool window, one click away from the panel.
    service<VcsLogApplicationSettings>().set(CommonUiProperties.SHOW_IN_EDITOR, false)
    // The window is j3's own, not an IDE's: no project and version-control menus in the top bar. The stripes down the sides have one button for each of j3's tool windows.
    j3.ui.removePlatformToolbarEntries()
    // j3 is no product of JetBrains: nothing in it opens their pages, their forms or their shop of plugins.
    j3.ui.removeForeignEntries()
    // A file that is only read is not rewritten with other line ends either.
    j3.ui.files.guardConverters()
    // The bottom bar is j3's too: of the platform's widgets only the ones the boards draw stay.
    j3.ui.keepOnlyJ3Widgets()
    service<J3WorkspaceOpener>().open()
  }
}

/** The theme and the settings of the j3 window. On the UI thread: the platform changes both there only. */
private fun windowLook() {
  // The theme's other pair of grounds is put on when the theme is: taking the setting off does not take them off.
  val otherGrounds = UISettings.getInstance().differentToolwindowBackground
  UISettings.getInstance().apply {
    hideToolStripes = false
    // The left of the bottom bar is shown only with the platform's path of the file set to be there. j3 puts its
    // own words in that place (j3.ui.J3StatusWidget).
    showNavigationBar = true
    navBarLocation = com.intellij.ide.ui.NavBarLocation.BOTTOM
    // j3 has one window: its top bar is the ground of the window, as the boards draw it, with no colour of a project.
    differentiateProjects = false
    // The grounds of the window and of its panels are the theme's own, as the boards have them, not its other pair.
    differentToolwindowBackground = false
    // A click in Files opens the file in the one tab that the next click uses again, its name in italics, as the boards draw it.
    openInPreviewTabIfPossible = true
    fireUISettingsChanged()
  }
  // A fresh j3 is in its own dark theme, which has the colours of the boards.
  j3.ui.applyJ3Theme()
  // The theme is put on again with its own grounds.
  if (otherGrounds) com.intellij.ide.ui.LafManager.getInstance().applyAltColors()
}

@Service(Service.Level.APP)
internal class J3WorkspaceOpener(private val scope: CoroutineScope) {
  /**
   * Opens the workspace [id]; null is the current one ([j3.workspaces.WorkspaceStore.current]), as at the start. A
   * workspace whose window is open has it brought to the front.
   */
  fun open(id: String? = null, replacing: Project? = null) {
    scope.launch {
      // No window opens, and no workspace becomes current, over a home that another j3 holds.
      try {
        j3.threads.HomeGuard.ensureOwned()
      }
      catch (_: j3.threads.HomeInUseException) {
        return@launch
      }
      // Before anything opens: the window that is replaced may have a thread in the terminal.
      if (replacing == null) openWanted(id, null)
      else j3.sessions.ThreadSessions.getInstance().let { sessions ->
        sessions.visitExit.during({ kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.EDT) { replacing.isDisposed || sessions.mayClose(replacing) } }) { openWanted(id, replacing) }
      }
    }
  }

  /** Opens the workspace [id] as [open] does, and closes the window [replacing] at the end. */
  private suspend fun openWanted(id: String?, replacing: Project?) {
    // Threads are watched from before the window opens: nothing that happens is lost to a late start. Off the UI
    // thread: the threads are read from the disk.
    // The window opens whether or not that worked.
    try {
      kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { j3.attention.AttentionService.getInstance() }
    }
    catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    }
    catch (e: Exception) {
      LOG.warn("j3: threads that need the user are not watched", e)
    }
    // The look of the window is set on the UI thread, before the window is built. The window opens whether or
    // not that worked.
    try {
      kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.EDT + com.intellij.openapi.application.ModalityState.any().asContextElement()) { windowLook() }
    }
    catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    }
    catch (e: Exception) {
      LOG.warn("j3: the look of the window was not set", e)
    }
    val (wanted, folder) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { folderToOpen(id) } ?: run {
      LOG.warn("j3: the folder of the workspace Default is not j3's own; nothing was opened")
      return
    }
    val open = com.intellij.openapi.project.ProjectManager.getInstance().openProjects.firstOrNull { !it.isDisposed && J3Workspace.workspaceIdOf(it) == wanted }
    if (open != null) {
      kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.EDT) {
        ProjectUtil.focusProjectWindow(open, true)
        // The window it was to replace goes, as after an open.
        if (replacing != null && replacing != open && !replacing.isDisposed) com.intellij.openapi.project.ProjectManager.getInstance().closeAndDispose(replacing)
      }
      kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { setCurrent(wanted) }
      return
    }
    // Without this the platform blocks on a "trust this folder?" dialog for a folder the user never chose.
    TrustedPathsSettings.getInstance().addTrustedPath(J3Paths.home().toString())
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { J3Workspace.checkBeforeOpen(folder) }
    // A workspace gets a window of its own: the platform never asks where. A window it replaces is closed only once
    // the new one is open, and becomes current then: an open that was cancelled or failed changes nothing.
    val task = com.intellij.ide.impl.OpenProjectTask { forceOpenInNewFrame = true }
    if (ProjectUtil.openOrImportAsync(folder, task) == null) return
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { setCurrent(wanted) }
    if (replacing != null) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.EDT) {
      if (!replacing.isDisposed) com.intellij.openapi.project.ProjectManager.getInstance().closeAndDispose(replacing)
    }
  }

  /**
   * The workspace to open for [id] and its folder: the current one for null; Default for a workspace that cannot be
   * opened ([j3.workspaces.WorkspaceStore.folder]). Default's record is kept from the first start on. Off the UI thread.
   */
  private fun folderToOpen(id: String?): Pair<String, Path>? {
    val workspaces = j3.workspaces.WorkspacesService.getInstance()
    val store = workspaces.store
    store.keepDefault()
    val target = j3.workspaces.openTarget(id ?: store.current().id) { store.folder(it) } ?: return null
    // Default's folder may not be there yet; the store has checked it is no link.
    if (target.first == j3.workspaces.DEFAULT_ID) Files.createDirectories(target.second)
    return target
  }

  private fun setCurrent(id: String) {
    val workspaces = j3.workspaces.WorkspacesService.getInstance()
    workspaces.store.setCurrent(id)
    workspaces.reload()
  }
}

internal class J3WorkspaceOpenedMarker : ProjectActivity {
  override suspend fun execute(project: Project) {
    if (!J3Workspace.isWorkspace(project)) return
    LOG.info("j3 workspace opened")
    // Files are read until the user asks to edit one: j3's rule, and no second question from the platform.
    j3.ui.files.ownWriteRule(project)
    project.service<RootAttacher>().start()
    // From here on the user is told about threads that need them, the thread in front of this window seen as it is.
    j3.attention.AttentionService.getInstance().watch(project)
    // The tool windows get their places once; after that the user's layout is kept.
    project.service<j3.ui.windows.J3WindowShell>().start()
    project.service<j3.ui.windows.PlanWindowFollow>().start()
  }
}
