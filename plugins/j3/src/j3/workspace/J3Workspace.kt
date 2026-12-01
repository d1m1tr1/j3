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
 * j3 shows every project's threads in one window. That window is a single internal project opened on an empty folder;
 * the user's repositories are attached to it as version-control roots instead of being opened as projects of their own.
 */
object J3Workspace {
  fun isWorkspace(project: Project): Boolean {
    val base = project.basePath ?: return false
    return Path.of(base).normalize() == J3Paths.workspace().normalize()
  }

  /** The id of the workspace whose window [project] is; null for a project that is no workspace's window. */
  fun workspaceIdOf(project: Project): String? = if (isWorkspace(project)) j3.workspaces.DEFAULT_ID else null

  /** Opens the window of the workspace [id], or brings it to the front. */
  fun openWorkspace(@Suppress("UNUSED_PARAMETER") id: String) {
    service<J3WorkspaceOpener>().open()
  }
}

/** Opens the workspace when the app starts with nothing else to open. */
internal class J3WorkspaceStarter : AppLifecycleListener {
  override fun appFrameCreated(commandLineArgs: List<String>) {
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
  fun open() {
    scope.launch {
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
      val workspace = J3Paths.workspace()
      Files.createDirectories(workspace)
      // Without this the platform blocks on a "trust this folder?" dialog for a folder the user never chose.
      TrustedPathsSettings.getInstance().addTrustedPath(J3Paths.home().toString())
      ProjectUtil.openOrImportAsync(workspace)
    }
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
