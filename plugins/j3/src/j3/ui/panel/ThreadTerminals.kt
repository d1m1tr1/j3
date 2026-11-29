package j3.ui.panel

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.terminal.ui.TerminalWidget
import j3.sessions.ThreadSessions
import j3.threads.ThreadState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.plugins.terminal.LocalTerminalDirectRunner
import org.jetbrains.plugins.terminal.shellStartupOptions
import java.nio.file.Files
import java.nio.file.Path

/** A terminal that runs: its widget, and what ends it with its shell. */
internal class RunningTerminal(val widget: TerminalWidget, val disposable: Disposable) {
  /** Set when the terminal was first on screen: its shell is asked for then. */
  @Volatile var shownOnce = false
}

/**
 * The terminals of the threads, shown in the Terminal window. A terminal belongs to one thread and
 * starts in that thread's folder, with the shell and the environment of the terminal settings. It runs until it is
 * closed, its thread is settled or deleted, or the project closes. j3 types into a terminal only the script the user
 * clicked. The terminals are made, read and ended on the UI thread.
 */
@OptIn(FlowPreview::class)
@Service(Service.Level.PROJECT)
internal class ThreadTerminals(private val project: Project, private val scope: CoroutineScope) : Disposable {
  private val sessions get() = ThreadSessions.getInstance()
  private val book = TerminalBook(::start, ::end)
  private val _problem = MutableStateFlow<Pair<String, String>?>(null)

  /** Goes up when a terminal is opened or closed, or another one is shown. */
  val revision: StateFlow<Long> get() = book.revision

  /** Why the last terminal asked for could not be started: the thread, and the reason. */
  val problem: StateFlow<Pair<String, String>?> = _problem

  init {
    scope.launch {
      // A thread that was settled or deleted has no use for its terminals: they end, with their shells.
      sessions.store.revision.sample(CHECK_EVERY_MS).collect {
        withContext(Dispatchers.EDT) { if (book.threads().isNotEmpty()) book.retain(::alive) }
      }
    }
  }

  private fun alive(threadId: String): Boolean {
    // A terminal of a project, with no thread, ends when j3 closes.
    if (j3.ui.windows.ownerProject(threadId) != null) return true
    val thread = sessions.store.get(threadId)
    return thread != null && thread.state != ThreadState.SETTLED && !sessions.isDeleting(threadId)
  }

  fun of(threadId: String): List<TerminalEntry<RunningTerminal>> = book.of(threadId)
  fun shown(threadId: String): TerminalEntry<RunningTerminal>? = book.shown(threadId)
  fun select(threadId: String, id: Int) = book.select(threadId, id)
  fun close(threadId: String, id: Int) = book.close(threadId, id)

  /** Every owner with a terminal, in the order each first opened one. */
  fun owners(): List<String> = book.threads().toList()

  /** Whose terminal [id] is. */
  fun ownerOf(id: Int): String? = book.ownerOf(id)

  /**
   * Starts a terminal named [name] in [folder] for [owner]: a project with no thread, or a thread that asks for a
   * repository of its project folder. The folder is looked at off the UI thread, and no terminal starts in a
   * folder that is not there. [then] runs on the UI thread with the terminal, or with null.
   */
  fun openIn(owner: String, folder: String, name: String, then: (TerminalEntry<RunningTerminal>?) -> Unit = {}) {
    scope.launch {
      val there = withContext(Dispatchers.IO) { Files.isDirectory(Path.of(folder)) }
      withContext(Dispatchers.EDT) {
        val entry = when {
          project.isDisposed || !alive(owner) -> null
          !there -> {
            _problem.value = owner to "The folder $folder is not there, so no terminal was started."
            null
          }
          else -> try {
            _problem.value = null
            book.open(owner, folder, name)
          }
          catch (e: Exception) {
            _problem.value = owner to "The terminal could not be started: ${e.message ?: e.javaClass.simpleName}"
            null
          }
        }
        then(entry)
      }
    }
  }

  /** The user's shell as a tab is named after it. */
  fun shell(): String = shellName()

  /**
   * Starts a terminal for the thread [threadId] in its folder, named [name] or after the shell. With a [command],
   * which is a script the user clicked, the command is typed there and run. [then] runs on the UI thread with the
   * terminal, or with null when none was started.
   */
  fun open(threadId: String, name: String? = null, command: String? = null, then: (TerminalEntry<RunningTerminal>?) -> Unit = {}) {
    scope.launch {
      fun folderNow() = sessions.store.get(threadId)?.workDir
      val settled = withContext(Dispatchers.IO) { settledFolder(::folderNow) { Files.isDirectory(Path.of(it)) } }
      withContext(Dispatchers.EDT) {
        val folder = settled?.first
        val entry = when {
          project.isDisposed || !alive(threadId) -> null
          // The thread moved to another folder while this one was looked at: no terminal starts in the old one.
          folder == null || folderNow() != folder -> {
            _problem.value = threadId to "The thread's folder changed while the terminal was started. Try again."
            null
          }
          !settled.second -> {
            _problem.value = threadId to "The folder $folder is not there, so no terminal was started."
            null
          }
          else -> try {
            _problem.value = null
            book.open(threadId, folder, name ?: j3.ui.windows.terminalTabName(shellName(), sessions.store.get(threadId)?.title, null)).also { if (command != null) it.widget.widget.sendCommandToExecute(command) }
          }
          catch (e: Exception) {
            _problem.value = threadId to "The terminal could not be started: ${e.message ?: e.javaClass.simpleName}"
            null
          }
        }
        then(entry)
      }
    }
  }

  private fun start(workDir: String): RunningTerminal {
    val disposable = Disposer.newDisposable(this, "j3 terminal")
    try {
      // The session starts when the terminal is first shown, so it starts at the size it has on screen.
      val widget = LocalTerminalDirectRunner.createTerminalRunner(project).startShellTerminalWidget(disposable, shellStartupOptions(workDir), true)
      val running = RunningTerminal(widget, disposable)
      // Also for a shell that comes when the terminal is gone: after the wait of [end], or with the project.
      val shell = ShellEnd<com.jediterm.terminal.TtyConnector> { it.close() }
      widget.ttyConnectorAccessor.executeWithTtyConnector { shell.arrived(it) }
      Disposer.register(disposable) { shell.terminalGone() }
      com.intellij.util.ui.update.UiNotifyConnector.doWhenFirstShown(widget.component, { running.shownOnce = true }, disposable)
      return running
    }
    catch (e: Exception) {
      Disposer.dispose(disposable)
      throw e
    }
  }

  /**
   * Ends a terminal with its shell. A terminal whose shell is still starting is ended when it has the shell, or
   * after a wait when none comes. A shell that comes after that is closed where the terminal was started ([start]).
   */
  private fun end(running: RunningTerminal) {
    if (endsAtOnce(running.widget.ttyConnector != null, running.shownOnce, project.isDisposed)) {
      Disposer.dispose(running.disposable)
      return
    }
    val ended = java.util.concurrent.atomic.AtomicBoolean()
    fun endNow() {
      if (ended.compareAndSet(false, true)) com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater { Disposer.dispose(running.disposable) }
    }
    running.widget.ttyConnectorAccessor.executeWithTtyConnector { endNow() }
    scope.launch {
      kotlinx.coroutines.delay(SHELL_START_WAIT_MS)
      endNow()
    }
  }

  /** The user's shell as a terminal is named after it: `zsh`. */
  private fun shellName(): String = System.getenv("SHELL")?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "Terminal"

  /** The terminals are children of this service: they end with it. */
  override fun dispose() {
  }

  private companion object {
    const val CHECK_EVERY_MS = 500L
    const val SHELL_START_WAIT_MS = 15_000L
  }
}
