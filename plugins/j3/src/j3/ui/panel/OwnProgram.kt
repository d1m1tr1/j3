package j3.ui.panel

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.configurations.PtyCommandLine
import com.intellij.openapi.project.Project
import com.intellij.terminal.pty.PtyProcessTtyConnector
import com.jediterm.terminal.TtyConnector
import j3.agents.OwnTerminal
import j3.form
import org.jetbrains.plugins.terminal.LocalTerminalDirectRunner
import org.jetbrains.plugins.terminal.ShellStartupOptions
import java.nio.file.Path

/** [program] and where it is started: the real [folder], and which folder that was when it was looked at ([identity], of [folderIdentity]). [process] is told of its start. */
internal class OwnStart(val program: OwnTerminal, val folder: String, val identity: String, val process: OwnProcess)

/** Whether [folder] is still the folder that was looked at: there under its real name, and the same one. Not for the UI thread. */
internal fun sameFolder(folder: String, identity: String): Boolean =
  stillProven(runCatching { Path.of(folder).toRealPath().form() }.getOrNull(), folder) && folderIdentity(Path.of(folder)) == identity

/** The one of the [open] windows whose terminal `Show terminal` shows: where the program runs, and one with the tab of a program that ended only when none runs. Null when none has one. */
internal fun <W> windowToShow(open: List<W>, runs: (W) -> Boolean, hasTab: (W) -> Boolean): W? = open.firstOrNull(runs) ?: open.firstOrNull(hasTab)

/**
 * The process of the agent's own program, from before its start to its end, whatever becomes of its tab: [ended] comes
 * once, when the process is gone, with its exit code, or with null when none came. The tab does not say it: a process
 * can be there before the terminal has it, and one whose tab was closed meanwhile never gets there. For any thread.
 */
internal class OwnProcess(private val stopped: () -> Boolean = { false }, private val ended: (Int?) -> Unit) {
  private enum class At { WAITING, STARTING, OVER }

  private var at = At.WAITING

  /** The process that [make] gives, after [look] found nothing against it. It is not asked when the tab was closed before, or when a Stop came until then ([stopped]). */
  fun start(look: () -> Unit = {}, make: () -> Process): Process {
    synchronized(this) {
      if (at != At.WAITING) throw java.io.IOException("the terminal was closed")
      at = At.STARTING
    }
    val process = try {
      look()
      if (stopped()) throw java.io.IOException("it was stopped")
      make()
    }
    catch (e: Throwable) {
      over(null)
      throw e
    }
    process.onExit().whenComplete { done, _ -> over(runCatching { done?.exitValue() }.getOrNull()) }
    return process
  }

  /** The tab is closed. Before the start no process comes any more. After it the process ends with the tab, and says so itself. */
  fun closed() {
    if (synchronized(this) { at == At.WAITING }) over(null, only = At.WAITING)
  }

  private fun over(exit: Int?, only: At? = null) {
    synchronized(this) {
      if (at == At.OVER || (only != null && at != only)) return
      at = At.OVER
    }
    ended(exit)
  }
}

/**
 * Starts the agent's own program as the process of a terminal (#30). The start of the platform is not used: it writes
 * the environment of what it starts into the log, and this one is all of the user's, with the keys that they export.
 */
internal class OwnProgramRunner(project: Project, val start: OwnStart) : LocalTerminalDirectRunner(project) {
  override fun createTtyConnector(startupOptions: ShellStartupOptions): TtyConnector {
    val size = startupOptions.initialTermSize
    val argv = start.program.argv
    // A folder that went, or was replaced, since it was looked at: the program would go on in another place.
    val process = start.process.start(look = { if (!sameFolder(start.folder, start.identity)) throw java.io.IOException("the folder is gone") }) {
      val line = PtyCommandLine(argv)
        .withInitialColumns(size?.columns ?: 80).withInitialRows(size?.rows ?: 24)
        .withWorkingDirectory(Path.of(start.folder))
        .withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.NONE)
        .withEnvironment(start.program.env) as PtyCommandLine
      // Not `createProcess`: without a terminal of its own it would start the program all the same.
      line.startProcessWithPty(argv)
    }
    return try {
      PtyProcessTtyConnector(process, Charsets.UTF_8)
    }
    catch (e: Throwable) {
      // No terminal gets it, so no tab ends it.
      process.destroy()
      throw e
    }
  }

  override fun isTerminalSessionPersistent(): Boolean = false
}
