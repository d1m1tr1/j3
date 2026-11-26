package j3.ui.panel

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import j3.threads.J3Thread
import org.jetbrains.plugins.terminal.TerminalToolWindowManager

/** Terminal tabs that belong to a thread: opened in the thread's folder, so commands run where the agent works. */
object ThreadTerminals {
  /** Opens a new terminal tab in the thread's folder. With a [command], types it there and runs it. */
  fun open(project: Project, thread: J3Thread, command: String? = null, tabName: String = thread.title) {
    ApplicationManager.getApplication().invokeLater {
      if (project.isDisposed) return@invokeLater
      // The builder that replaces this call is not in this platform version's public surface yet.
      @Suppress("DEPRECATION")
      val widget = TerminalToolWindowManager.getInstance(project).createShellWidget(thread.workDir, tabName, true, true)
      if (command != null) widget.sendCommandToExecute(command)
    }
  }
}
