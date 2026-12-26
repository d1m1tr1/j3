package j3.ui.panel

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.configurations.PtyCommandLine
import com.intellij.openapi.project.Project
import com.intellij.terminal.pty.PtyProcessTtyConnector
import com.jediterm.terminal.TtyConnector
import j3.agents.OwnTerminal
import org.jetbrains.plugins.terminal.LocalTerminalDirectRunner
import org.jetbrains.plugins.terminal.ShellStartupOptions
import java.nio.file.Path
import java.util.concurrent.CompletableFuture

/** [program] and where it is started: the real [folder], and which folder that was when it was looked at ([identity], of [folderIdentity]). */
internal class OwnStart(val program: OwnTerminal, val folder: String, val identity: String)

/** Whether [folder] is still the folder that was looked at: there under its real name, and the same one. Not for the UI thread. */
internal fun sameFolder(folder: String, identity: String): Boolean =
  stillProven(runCatching { Path.of(folder).toRealPath().toString() }.getOrNull(), folder) && folderIdentity(Path.of(folder)) == identity

/**
 * Starts the agent's own program as the process of a terminal (#30). The start of the platform is not used: it writes
 * the environment of what it starts into the log, and this one is all of the user's, with the keys that they export.
 * [failed] completes when the program could not be started: no process comes then.
 */
internal class OwnProgramRunner(project: Project, val start: OwnStart) : LocalTerminalDirectRunner(project) {
  val failed: CompletableFuture<Unit> = CompletableFuture()

  override fun createTtyConnector(startupOptions: ShellStartupOptions): TtyConnector {
    try {
      // A folder that went, or was replaced, since it was looked at: the program would go on in another place.
      if (!sameFolder(start.folder, start.identity)) throw java.io.IOException("the folder is gone")
      val size = startupOptions.initialTermSize
      val argv = start.program.argv
      val line = PtyCommandLine(argv)
        .withInitialColumns(size?.columns ?: 80).withInitialRows(size?.rows ?: 24)
        .withWorkingDirectory(Path.of(start.folder))
        .withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.NONE)
        .withEnvironment(start.program.env) as PtyCommandLine
      // Not `createProcess`: without a terminal of its own it would start the program all the same.
      return PtyProcessTtyConnector(line.startProcessWithPty(argv), Charsets.UTF_8)
    }
    catch (e: Exception) {
      failed.complete(Unit)
      throw e
    }
  }

  override fun isTerminalSessionPersistent(): Boolean = false
}
