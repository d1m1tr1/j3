package j3.ui.panel

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.terminal.ui.TerminalWidget
import j3.form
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
internal class RunningTerminal(val widget: TerminalWidget, val disposable: Disposable, /** The folder that its shell was started in. */ val folder: String) {
  /** Set when the shell of the terminal is asked for: at its start, or when it was first on screen. */
  @Volatile var shownOnce = false

  /** The agent whose own program runs here in place of a shell; null for every other terminal. On the UI thread. */
  var agentId: String? = null

  /** Runs when the terminal is asked to end, before its shell is waited for: a command it was to run is given up then. */
  @Volatile var closing: (() -> Unit)? = null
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

  /** The projects of j3 as the file last said; null before it was read. Declared before `init`, whose coroutines use it. */
  @Volatile
  private var projects: Set<String>? = null

  init {
    scope.launch {
      // A thread that was settled or deleted has no use for its terminals: they end, with their shells.
      sessions.store.revision.sample(CHECK_EVERY_MS).collect {
        withContext(Dispatchers.EDT) { if (book.threads().isNotEmpty()) book.retain(::alive) }
      }
    }
    scope.launch {
      // A project that was removed from j3 has no use for its terminals either. The list is a small file: it is read off the UI thread.
      while (true) {
        kotlinx.coroutines.delay(PROJECTS_EVERY_MS)
        val owned = withContext(Dispatchers.EDT) { book.threads().any { j3.ui.windows.ownerProject(it) != null } }
        if (!owned) continue
        projects = withContext(Dispatchers.IO) { runCatching { j3.projects.J3Projects().list().toSet() }.getOrNull() } ?: continue
        withContext(Dispatchers.EDT) { book.retain(::alive) }
      }
    }
  }

  private fun alive(owner: String): Boolean {
    val thread = if (j3.ui.windows.ownerProject(owner) != null) null else sessions.store.get(owner)
    // Before the list of projects was read once, a project counts as there.
    return ownerAlive(owner, projects ?: setOfNotNull(j3.ui.windows.ownerProject(owner)), thread != null, thread?.state == ThreadState.SETTLED, sessions.isDeleting(owner))
  }

  /** The folder of [owner]: that of the project, or the folder the thread works in. */
  private fun ownerFolder(owner: String): String? = j3.ui.windows.ownerProject(owner) ?: sessions.store.get(owner)?.workDir

  /** Looks at [wanted] on the disk at this moment, for a terminal of [owner]. Not for the UI thread. */
  private fun proven(owner: String, wanted: String): StartFolder {
    fun real(path: String?) = path?.let { runCatching { Path.of(it).toRealPath().form() }.getOrNull() }
    val there = real(wanted)
    // The list of projects is read here too: a start that is on its way when its project is removed is dropped.
    if (j3.ui.windows.ownerProject(owner) != null) runCatching { j3.projects.J3Projects().list().toSet() }.getOrNull()?.let { projects = it }
    return startFolder(wanted, there, there != null && Files.isDirectory(Path.of(there)), real(ownerFolder(owner)))
  }

  /**
   * Looks at what the shell of [entry] reports once it runs. A shell that is not where it was started, because the
   * folder went in the moment between the look and the start, is ended: the platform puts such a shell elsewhere.
   */
  private fun watchStart(owner: String, entry: TerminalEntry<RunningTerminal>, folder: String) {
    if (j3.ui.windows.ownerProject(owner) == null && j3.ui.web.browserEnabled()) {
      val target = j3.ui.web.PreviewTarget(project, owner, scope)
      val terminal = org.jetbrains.plugins.terminal.ShellTerminalWidget.asShellJediTermWidget(entry.widget.widget)
      terminal?.addMessageFilter(object : com.intellij.execution.filters.UrlFilter(project) {
        override fun buildHyperlinkInfo(url: String): com.intellij.execution.filters.HyperlinkInfo {
          if (j3.ui.web.browserUrl(url) == null) return super.buildHyperlinkInfo(url)
          return com.intellij.execution.filters.HyperlinkInfo { if (alive(owner)) target.link(url) }
        }
      })
    }
    entry.widget.widget.ttyConnectorAccessor.executeWithTtyConnector { connector ->
      scope.launch(Dispatchers.IO) {
        val process = org.jetbrains.plugins.terminal.ShellTerminalWidget.getProcessTtyConnector(connector)?.process ?: return@launch
        if (j3.ui.windows.ownerProject(owner) == null) j3.ui.web.PreviewRoots.started(owner, process)
        val reported = runCatching { com.intellij.openapi.components.service<org.jetbrains.plugins.terminal.arrangement.ProcessInfoUtil>().getCurrentWorkingDirectory(process) }.getOrNull()
          ?.let { runCatching { Path.of(it).toRealPath().form() }.getOrDefault(it) }
        // Still there only as the very folder that was looked at: a link put in its place is another folder.
        val there = stillProven(runCatching { Path.of(folder).toRealPath().form() }.getOrNull(), folder)
        if (!startedElsewhere(reported, folder, there)) return@launch
        withContext(Dispatchers.EDT) {
          book.close(owner, entry.id)
          _problem.value = owner to "${j3.repos.folderName(folder)} is gone"
        }
      }
    }
  }

  fun of(threadId: String): List<TerminalEntry<RunningTerminal>> = book.of(threadId)
  fun shown(threadId: String): TerminalEntry<RunningTerminal>? = book.shown(threadId)
  fun select(threadId: String, id: Int) = book.select(threadId, id)
  fun close(threadId: String, id: Int) = book.close(threadId, id)

  /** Ends every terminal of [threadId]: it was archived. */
  fun closeThread(threadId: String) = book.closeThread(threadId)

  /** Every owner with a terminal, in the order each first opened one. */
  fun owners(): List<String> = book.threads().toList()

  /** The folders in which commands that j3 runs itself ([runCommand]) have not ended, by the id of their terminals. Written on any thread. */
  private val commandFolders = java.util.concurrent.ConcurrentHashMap<Int, String>()

  /**
   * The folders where a terminal can write now: of each command that j3 runs itself and that has not ended, and while
   * the Terminal window is on screen of every open terminal, by the folder it was started in. A thread can work in
   * another folder by now. On the UI thread.
   */
  fun foldersAtWork(): Set<String> =
    if (com.intellij.openapi.wm.ToolWindowManager.getInstance(project).getToolWindow(j3.ui.windows.J3Window.TERMINAL.id)?.isVisible != true) commandFolders.values.toSet()
    else commandFolders.values.toSet() + book.threads().flatMapTo(HashSet()) { owner -> book.of(owner).map { it.widget.folder } }

  /**
   * The folders of each command that j3 runs itself and has not ended, and of every open terminal, whether the
   * Terminal window is on screen or not: what a removal of a project must wait for (issue #10). On the UI thread.
   */
  fun foldersOpen(): Set<String> = commandFolders.values.toSet() + book.threads().flatMapTo(HashSet()) { owner -> book.of(owner).map { it.widget.folder } }

  /** Whose terminal [id] is. */
  fun ownerOf(id: Int): String? = book.ownerOf(id)

  /**
   * Starts a terminal named [name] in [folder] for [owner]: a project with no thread, or a thread that asks for a
   * repository of its project folder. The folder is looked at off the UI thread, and no terminal starts in a
   * folder that is not there. [then] runs on the UI thread with the terminal, or with null.
   */
  fun openIn(owner: String, folder: String, name: String, then: (TerminalEntry<RunningTerminal>?) -> Unit = {}) {
    scope.launch {
      val start = withContext(Dispatchers.IO) { proven(owner, folder) }
      withContext(Dispatchers.EDT) {
        val entry = when {
          project.isDisposed || !alive(owner) -> null
          start is StartFolder.Refused -> {
            _problem.value = owner to start.reason
            null
          }
          else -> try {
            _problem.value = null
            val real = (start as StartFolder.Start).folder
            book.open(owner, real, name).also { watchStart(owner, it, real) }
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

  /** [openIn], and then [command], a command of the project that the user clicked, is typed there and run. */
  fun runIn(owner: String, folder: String, name: String, command: String) = openIn(owner, folder, name) { entry -> entry?.widget?.let { type(it, command) } }

  /** Types [command], a project's own that the user clicked, into [terminal] and runs it. The computer stays awake while the shell has something running. */
  private fun type(terminal: RunningTerminal, command: String) {
    val ended = j3.power.KeepAwakeService.getInstance().runs.began()
    Disposer.register(terminal.disposable) { ended() }
    terminal.widget.ttyConnectorAccessor.executeWithTtyConnector { connector ->
      // Which shell it is, is known once it runs. The command goes first: what is thrown in here is not seen by anybody.
      val program = (com.intellij.terminal.JBTerminalWidget.asJediTermWidget(terminal.widget) as? org.jetbrains.plugins.terminal.ShellTerminalWidget)?.shellCommand
      terminal.widget.sendCommandToExecute(projectCommandLine(command, program, j3.agents.ON_WINDOWS))
      val shell = j3.power.shellHandle(org.jetbrains.plugins.terminal.ShellTerminalWidget.getProcessTtyConnector(connector)?.process)
      scope.launch(Dispatchers.IO) { j3.power.awaitQuietShell { shell != null && shell.isAlive && shell.children().findAny().isPresent } }.invokeOnCompletion { ended() }
    }
  }

  /** What the next terminal is started with in place of a shell: taken by [start]. On the UI thread. */
  private var startWith: GuardedRun? = null

  /** The agent's own program that the next terminal is started with: taken by [start]. On the UI thread. */
  private var startOwn: OwnStart? = null

  /** For a dev command: runs off the UI thread between the look at the folder of a command and the start of its terminal. */
  @Volatile internal var afterLookForDev: ((String) -> Unit)? = null

  /** The terminal of each card "Run this yourself", by thread and card. On the UI thread. */
  private val runs = HashMap<String, Int>()

  /**
   * Runs [command], which the user pressed for on the card [key] of the thread [threadId], as the process of a
   * new terminal of that thread, in [folder]: the output is seen there. The folder is looked at off the UI thread
   * and must lie in the thread's folder, as for every terminal ([startFolder]). The platform may start a process
   * elsewhere when the folder goes in that moment, and it logs what it starts: so the process is j3's guard
   * ([guardedRun]), which looks at the folder itself right before the command, and the command reaches it in a
   * file of the j3 home that only the user reads and that the guard removes. [started] gets null once the
   * terminal is there, or why none was started. [ended] gets the exit code and the text the terminal holds then:
   * [RUN_GONE_EXIT] and [RUN_GONE] when the folder was gone and nothing ran. Neither the command nor that text is logged.
   * [gone] runs once for a terminal that was started, when its process is no more: it ended, or none ever came. A
   * terminal that is closed while its process is not known to be gone says [stopping]: [ended] comes only when the
   * process is gone ([RunEnding]), so that no second run starts beside one that still runs.
   */
  fun runCommand(threadId: String, key: String, folder: String, command: String, started: (String?) -> Unit, gone: () -> Unit = {}, stopping: () -> Unit = {}, ended: (Int?, String) -> Unit) {
    scope.launch {
      var file: Path? = null
      var handed = false
      var once: RunFileOnce? = null
      /** Takes the file of the command away, once, off the UI thread, also when the project closes meanwhile: [then] gets whether it was still there. */
      fun takeFile(then: (Boolean) -> Unit = {}) {
        val taker = synchronized(runs) { once ?: RunFileOnce(file).also { once = it } }
        com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread { then(taker.take()) }
      }
      try {
      val (start, inode) = withContext(Dispatchers.IO) {
        // A folder the guard could not compare by name, or a command it could not run as written, is refused here, in plain words, before anything is written or started.
        val looked = proven(threadId, folder).let { found -> (found as? StartFolder.Start)?.let { guardCannotCheck(it.folder) ?: commandCannotRun(command) }?.let { StartFolder.Refused(it) } ?: found }
        // Which folder it is, and not only what it is called: the guard asks for the same one. Then the name is looked at once more.
        val inode = (looked as? StartFolder.Start)?.let { folderIdentity(Path.of(it.folder)) }
        val start = if (looked !is StartFolder.Start || (inode != null && stillProven(runCatching { Path.of(looked.folder).toRealPath().form() }.getOrNull(), looked.folder))) looked
        else StartFolder.Refused("${j3.repos.folderName(folder)} is gone")
        if (start is StartFolder.Start) {
          runCatching {
            sweepRunFiles(j3.J3Paths.run(), System.currentTimeMillis())
            file = writeRunFile(j3.J3Paths.run(), command)
          }
          afterLookForDev?.invoke(start.folder)
        }
        start to inode
      }
      withContext(Dispatchers.EDT) {
        if (project.isDisposed || !alive(threadId)) return@withContext started("the thread takes no terminal now")
        if (start !is StartFolder.Start) return@withContext started((start as StartFolder.Refused).reason)
        val written = file ?: return@withContext started("the command could not be handed to a terminal")
        if (j3.agents.ON_WINDOWS && settingsReachGuard(org.jetbrains.plugins.terminal.TerminalProjectOptionsProvider.getInstance(project).getEffectiveEnvData().envs.keys)) return@withContext started(RUN_SETTINGS)
        val entry = try {
          startWith = j3.ui.panel.withRunPath(guardedRun(System.getenv("SHELL"), start.folder, inode.orEmpty(), written.toString()), j3.agents.LoginPath.env(System.getenv())["PATH"])
          book.open(threadId, start.folder, runTabName(command))
        }
        catch (e: Exception) {
          return@withContext started("the terminal could not be started (${e.javaClass.simpleName})")
        }
        finally {
          startWith = null
        }
        runs["$threadId/$key"] = entry.id
        // As for every terminal: a process that is not where it was started, because the folder went in that moment, is ended.
        watchStart(threadId, entry, start.folder)
        started(null)
        // The file of the command is taken once ([RunFileOnce]): when the terminal is closed, so that a guard that comes
        // later finds no command, or at the end. A file that was still there then was not taken by the guard: the command did not run.
        fun fileTaken(): java.util.concurrent.CompletableFuture<Boolean> = java.util.concurrent.CompletableFuture<Boolean>().also { future -> takeFile { future.complete(it) } }
        // The end is said once, when the process is gone. A terminal closed before that says only that the command stops.
        val ending = RunEnding(stopping = { fileTaken(); stopping() }) { exit, text ->
          // Never on the thread that said the end, which can be the UI thread: the folder is looked at here.
          fileTaken().thenAcceptAsync({ left ->
            val there = stillProven(runCatching { Path.of(start.folder).toRealPath().form() }.getOrNull(), start.folder)
            if (nothingRan(exit, left, there)) ended(RUN_GONE_EXIT, RUN_GONE) else ended(exit, text)
          }, com.intellij.util.concurrency.AppExecutorUtil.getAppExecutorService())
        }
        // From here the end takes the file. A terminal that is closed gives its command up at once, also while its process is still awaited.
        handed = true
        entry.widget.closing = { ending.closed() }
        val goneSaid = java.util.concurrent.atomic.AtomicBoolean()
        commandFolders[entry.id] = folder
        val awake = j3.power.KeepAwakeService.getInstance().runs.began()
        fun processGone() {
          if (!goneSaid.compareAndSet(false, true)) return
          commandFolders.remove(entry.id)
          awake()
          // What the command wrote is there now. Its folder by the name that was asked for, as the windows know it.
          j3.changes.FolderAsks.getInstance().ask(folder, j3.changes.AskWhy.COMMAND_ENDED)
          gone()
        }
        Disposer.register(entry.widget.disposable) {
          ending.closed()
          // No process is known to this terminal. One may have been made all the same and be on its way here: when it
          // arrives its end is waited for below. When none arrives in the time a start may take, there is none.
          if (entry.widget.widget.ttyConnector == null) {
            com.intellij.util.concurrency.AppExecutorUtil.getAppScheduledExecutorService().schedule({
              if (processNeverCame(atTimer = false, askedAgain = entry.widget.widget.ttyConnector != null)) {
                processGone()
                ending.gone(null, "")
              }
            }, 2 * SHELL_START_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
          }
        }
        scope.launch {
          kotlinx.coroutines.delay(2 * SHELL_START_WAIT_MS)
          // No process came: the terminal is closed, so that none comes later and runs the command after its end was said.
          // Asked again on the UI thread, where a process arrives: one that came in this moment is waited for, and its end is its own to say.
          val atTimer = entry.widget.widget.ttyConnector != null
          if (!atTimer) withContext(Dispatchers.EDT) {
            if (!processNeverCame(atTimer, askedAgain = entry.widget.widget.ttyConnector != null)) return@withContext
            book.close(threadId, entry.id)
            ending.gone(null, "")
          }
        }
        entry.widget.widget.ttyConnectorAccessor.executeWithTtyConnector { connector ->
          val process = org.jetbrains.plugins.terminal.ShellTerminalWidget.getProcessTtyConnector(connector)?.process
          if (process == null) {
            ending.gone(null, "")
            processGone()
          }
          else process.onExit().whenComplete { done, _ ->
            processGone()
            val exit = runCatching { done?.exitValue() }.getOrNull()
            // The last of the output is drawn a moment after the process is gone. A project that closes meanwhile still gets the end.
            val told = scope.launch {
              kotlinx.coroutines.delay(RUN_OUTPUT_SETTLES_MS)
              val text = withContext(Dispatchers.EDT) { runCatching { entry.widget.widget.getText().toString() }.getOrDefault("") }
              ending.gone(exit, text)
            }
            told.invokeOnCompletion { ending.gone(exit, "") }
          }
        }
      }
      }
      finally {
        // A start that was given up on its way, or cut off with the project, leaves no command behind.
        if (!handed) takeFile()
      }
    }
  }

  /** The last terminal of the agent's own program of each thread, also after it has ended or was closed. On the UI thread. */
  private val ownPrograms = HashMap<String, Int>()

  /**
   * Runs [program], the agent's own, as the process of a new terminal of the thread [threadId] with the name [name],
   * in the thread's folder [folder] (#30). No shell and no words for one: the process is the program, so its end is the
   * end of the visit. The folder is looked at off the UI thread, and once more right before the start ([OwnProgramRunner]).
   * When [stopped] says so before the program is launched, none is, and its tab goes again.
   * [started] gets null once the terminal is there, or why none is. After null, [ended] comes once, when the
   * process is gone: by itself, by [closeOwnProgram], or with the terminal that the user closed. It gets the exit code;
   * null when that is not known or no process came, on any thread. The computer is not kept awake: j3 does not see whether the agent works there.
   */
  fun runOwnProgram(threadId: String, name: String, folder: String, program: j3.agents.OwnTerminal, stopped: () -> Boolean, started: (String?) -> Unit, ended: (Int?) -> Unit) {
    val told = java.util.concurrent.atomic.AtomicBoolean()
    fun started(why: String?) {
      if (told.compareAndSet(false, true)) started.invoke(why)
    }
    scope.launch {
      val (start, inode) = withContext(Dispatchers.IO) { proven(threadId, folder).let { it to (it as? StartFolder.Start)?.let { found -> folderIdentity(Path.of(found.folder)) } } }
      withContext(Dispatchers.EDT) {
        if (project.isDisposed || !alive(threadId)) return@withContext started("the thread takes no terminal now")
        if (start !is StartFolder.Start) return@withContext started((start as StartFolder.Refused).reason)
        val identity = inode ?: return@withContext started("${j3.repos.folderName(folder)} is gone")
        if (ownerFolder(threadId) != folder) return@withContext started("the thread's folder changed")
        if (stopped()) return@withContext started("it was stopped")
        // The one of the last visit says nothing any more. While its process runs no second one starts: the session has one writer.
        ownPrograms[threadId]?.let { last ->
          if (commandFolders.containsKey(last)) return@withContext started("it runs in a terminal of this thread already")
          book.close(threadId, last)
        }
        val number = java.util.concurrent.CompletableFuture<Int>()
        val process = OwnProcess(stopped) { exit ->
          // After [started], which is said below on this thread, in the moment in which the number is known.
          number.thenAccept { id ->
            commandFolders.remove(id)
            if (exit == null && stopped()) scope.launch(Dispatchers.EDT) { book.close(threadId, id) }
            j3.changes.FolderAsks.getInstance().ask(folder, j3.changes.AskWhy.COMMAND_ENDED)
            ended(exit)
          }
        }
        val entry = try {
          startOwn = OwnStart(program, start.folder, identity, process)
          book.open(threadId, start.folder, name)
        }
        catch (e: Exception) {
          return@withContext started("the terminal could not be started (${e.javaClass.simpleName})")
        }
        finally {
          startOwn = null
        }
        // Its tab is drawn after this.
        entry.widget.agentId = sessions.store.get(threadId)?.agentId
        ownPrograms[threadId] = entry.id
        commandFolders[entry.id] = folder
        entry.widget.closing = process::closed
        Disposer.register(entry.widget.disposable) { process.closed() }
        watchStart(threadId, entry, start.folder)
        started(null)
        number.complete(entry.id)
        scope.launch {
          // A terminal that never asked for its program asks for none any more.
          kotlinx.coroutines.delay(2 * SHELL_START_WAIT_MS)
          process.closed()
        }
      }
    }.invokeOnCompletion { started("the project was closed") }
  }

  /** Closes the terminal of the agent's own program of [threadId]: the program ends with it, and [runOwnProgram] says so. */
  fun closeOwnProgram(threadId: String) {
    // Its number stays known: until its process is gone, no other one is started.
    scope.launch(Dispatchers.EDT) { ownPrograms[threadId]?.let { book.close(threadId, it) } }
  }

  /** Shows the terminal of the agent's own program of [threadId], when it is still there. */
  fun showOwnProgram(threadId: String) {
    scope.launch(Dispatchers.EDT) { ownPrograms[threadId]?.let { book.ask(threadId, it) } }
  }

  /** The terminal that was asked for by itself, once ([TerminalBook.takeAsked]). On the UI thread. */
  internal fun takeAsked(listed: List<Int>): Int? = book.takeAsked(listed)

  /** Whether the agent's own program of [threadId] has its terminal here. On the UI thread. */
  internal fun hasOwnProgram(threadId: String): Boolean = ownPrograms[threadId]?.let { id -> book.of(threadId).any { it.id == id } } == true

  /** Whether the agent's own program of [threadId] runs here, or is about to. On the UI thread. */
  internal fun runsOwnProgram(threadId: String): Boolean = ownPrograms[threadId]?.let(commandFolders::containsKey) == true

  /** The stays in the terminal whose program runs here, by their ids. On the UI thread. */
  internal fun visitsHere(): Set<String> = ownPrograms.filterValues { commandFolders.containsKey(it) }.keys.mapNotNullTo(HashSet()) { id ->
    sessions.store.get(id)?.visit?.takeIf { it.state == j3.threads.VisitState.IN_TERMINAL }?.id
  }

  /** Says for [owner] why a command was not run, where the Terminal window says why a terminal did not start. */
  fun say(owner: String, reason: String) {
    _problem.value = owner to reason
  }

  /** Closes the terminal that [runCommand] started for [key] of [threadId]: its process ends with it. */
  fun closeRun(threadId: String, key: String) {
    scope.launch(Dispatchers.EDT) { runs.remove("$threadId/$key")?.let { book.close(threadId, it) } }
  }

  /** Shows the terminal of the card [key] of [threadId], when it is still there. */
  fun showRun(threadId: String, key: String) {
    scope.launch(Dispatchers.EDT) { runs["$threadId/$key"]?.let { book.select(threadId, it) } }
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
      val (settled, start) = withContext(Dispatchers.IO) {
        val settled = settledFolder(::folderNow) { Files.isDirectory(Path.of(it)) }
        settled to settled?.first?.let { proven(threadId, it) }
      }
      withContext(Dispatchers.EDT) {
        val folder = settled?.first
        val entry = when {
          project.isDisposed || !alive(threadId) -> null
          // The thread moved to another folder while this one was looked at: no terminal starts in the old one.
          folder == null || folderNow() != folder -> {
            _problem.value = threadId to "The thread's folder changed while the terminal was started. Try again."
            null
          }
          start !is StartFolder.Start -> {
            _problem.value = threadId to ((start as? StartFolder.Refused)?.reason ?: "${j3.repos.folderName(folder)} is gone")
            null
          }
          else -> try {
            _problem.value = null
            book.open(threadId, start.folder, name ?: j3.ui.windows.terminalTabName(shellName(), sessions.store.get(threadId)?.title, null)).also {
              watchStart(threadId, it, start.folder)
              if (command != null) type(it.widget, command)
            }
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
      // The shell starts now, in the folder that was looked at a moment ago, and takes the size of its tab when that is drawn.
      val run = startWith
      val own = startOwn?.let { OwnProgramRunner(project, it) }
      val widget = (own ?: LocalTerminalDirectRunner.createTerminalRunner(project))
        .startShellTerminalWidget(disposable, shellStartupOptions(Path.of(workDir).toString()) { options -> if (run != null) options.shellCommand(run.argv).envVariables(run.env) else if (own != null) options.shellCommand(own.start.program.argv) }, SHELL_START_WAITS_FOR_TAB)
      val running = RunningTerminal(widget, disposable, workDir)
      // Not where a command of a card runs: it reads what is typed as its own input, not as a path.
      if (run == null) installTerminalDrops(widget, disposable) { why ->
        book.threads().firstOrNull { owner -> book.of(owner).any { it.widget === running } }?.let { say(it, why) }
      }
      // Its shell is asked for already: a terminal that is ended before the shell is there waits for it ([end]).
      if (!SHELL_START_WAITS_FOR_TAB) running.shownOnce = true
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
    running.closing?.invoke()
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
    const val PROJECTS_EVERY_MS = 2_000L
    const val SHELL_START_WAIT_MS = 15_000L
    const val RUN_OUTPUT_SETTLES_MS = 400L
  }
}
