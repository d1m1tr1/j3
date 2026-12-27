package j3.power

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import j3.threads.J3Thread
import j3.threads.ThreadState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/*
 * The computer does not go to sleep by itself while agents work (#132, spec 2026-12-25-j3-keep-awake). Only that sleep is
 * stopped: the screen may turn off, and closing the lid or choosing Sleep work as always.
 */

/** What `pmset -g assertions`, `powercfg /requests` and `systemd-inhibit --list` show. */
internal const val AWAKE_NAME = "j3: agents are working"

/** How long the lock is held after the last work ended: the next turn then finds the computer awake. */
internal const val AWAKE_AFTER_MS = 60_000L

/** While work goes on the lock is looked at again: a sleep that the user chose can have ended it. */
internal const val AWAKE_AGAIN_MS = 300_000L

/**
 * Whether [thread] has work that a sleeping computer would stop, commands in the background aside: a running turn, a subagent, or a wait
 * for GitHub. A turn that waits for the user is none, nor is a thread that waits for a limit to end.
 */
private fun worksWithoutCommands(thread: J3Thread): Boolean =
  thread.state == ThreadState.WORKING || thread.live.subagents > 0 || thread.waits.any { it.outcome == null }

/** How long commands alone hold the lock: a dev server that was left running never ends. */
internal const val AWAKE_COMMANDS_MS = 2 * 3_600_000L

/** Work with no end that j3 could name, for [awakeUntil]. */
internal const val AWAKE_OPEN = Long.MAX_VALUE

/**
 * Until when the work of [threads] and of the commands of projects, which began at [runs], holds the lock, in epoch milliseconds: null when
 * nothing works. [starts] gives the starts of the commands that live in a thread.
 */
internal fun awakeUntil(threads: List<J3Thread>, runs: List<Long>, starts: (J3Thread) -> List<Long>): Long? {
  if (threads.any(::worksWithoutCommands)) return AWAKE_OPEN
  val commands = runs + threads.filter { it.live.commands > 0 }.flatMap(starts)
  if (commands.isEmpty()) return null
  return (commands + threads.mapNotNull { it.turnEnd }).max() + AWAKE_COMMANDS_MS
}

/** The lock of a system on its sleep. It ends with j3, whatever ends j3. Called from one coroutine at a time, off the UI thread. */
internal interface AwakeLock {
  /** Holds it from now on, or goes on holding it. False: this system does not let j3 do this. */
  fun take(): Boolean

  /** Lets go of it. Nothing when it is not held. */
  fun release()
}

/** Holds [lock] while there is work, until the time that [works] gives ([awakeUntil]), and for [afterMs] after work that ended, when the user has it [on]. */
internal class KeepAwake(
  scope: CoroutineScope, on: Flow<Boolean>, works: Flow<Long?>, private val lock: AwakeLock,
  private val afterMs: Long = AWAKE_AFTER_MS, private val againMs: Long = AWAKE_AGAIN_MS, private val now: () -> Long = System::currentTimeMillis,
) {
  private val _cannot = MutableStateFlow(false)

  /** The switch is on, and this system does not let j3 do this. */
  val cannot: StateFlow<Boolean> = _cannot

  init {
    scope.launch(Dispatchers.IO) {
      try {
        on.distinctUntilChanged().collectLatest { wanted ->
          lock.release()
          _cannot.value = false
          if (!wanted) return@collectLatest
          // Tried once here, also when nothing works: Settings can then say that it cannot be done. It is not tried again until the switch is turned on.
          if (!take()) return@collectLatest
          var first = true
          works.distinctUntilChanged().collectLatest { until ->
            if (until != null && now() < until) {
              first = false
              while (now() < until) {
                if (_cannot.value || !take()) return@collectLatest
                delay(minOf(againMs, until - now()).coerceAtLeast(1))
              }
              // Commands alone had their time. They go on, and the computer may sleep.
              lock.release()
            }
            else {
              if (!first) delay(afterMs)
              first = false
              lock.release()
            }
          }
        }
      }
      finally {
        lock.release()
      }
    }
  }

  private fun take(): Boolean = lock.take().also { if (!it) _cannot.value = true }
}

/** The commands of projects that run now, which no thread knows of. */
internal class ProjectRuns(private val now: () -> Long = System::currentTimeMillis) {
  private val _starts = MutableStateFlow<List<Long>>(emptyList())

  /** When each of them began, in epoch milliseconds. */
  val starts: StateFlow<List<Long>> = _starts

  /** A command began. What is given back says its end; a second call does nothing. */
  fun began(): () -> Unit {
    val ended = AtomicBoolean()
    val start = now()
    _starts.update { it + start }
    return { if (ended.compareAndSet(false, true)) _starts.update { it - start } }
  }
}

@Service(Service.Level.APP)
internal class KeepAwakeService(private val scope: CoroutineScope) {
  val runs: ProjectRuns = ProjectRuns()

  private val _cannot = MutableStateFlow(false)

  /** For the line under the switch in Settings. */
  val cannot: StateFlow<Boolean> = _cannot
  private val started = AtomicBoolean()

  /** From the start of the app, once the settings were read. */
  @OptIn(FlowPreview::class)
  fun start() {
    if (!started.compareAndSet(false, true)) return
    val settings = j3.settings.J3SettingsService.getInstance()
    settings.whenLoaded {
      val sessions = j3.sessions.ThreadSessions.getInstance()
      val store = sessions.store
      // A thread with live commands has its session. Without one the start of their reply says the least.
      val starts = { thread: J3Thread ->
        sessions.getOrNull(thread.id)?.liveWork?.value?.live.orEmpty().filter { it.kind == j3.sessions.LiveKind.COMMAND }.map { it.startedAt }.ifEmpty { listOfNotNull(thread.live.since) }
      }
      // A thread changes many times in a second while it works.
      val works = combine(store.revision.sample(LOOK_MS), runs.starts) { _, running -> awakeUntil(store.list(), running, starts) }
      val awake = KeepAwake(scope, settings.values.map { it.keepAwake }, works, awakeLock())
      scope.launch { awake.cannot.collect { _cannot.value = it } }
    }
  }

  companion object {
    private const val LOOK_MS = 500L

    fun getInstance(): KeepAwakeService = service()
  }
}

/** The process of a terminal's shell as the system knows it. The terminal's own [Process] has no [Process.toHandle]: it throws there, on every system. */
internal fun shellHandle(shell: Process?): ProcessHandle? =
  try { shell?.let { ProcessHandle.of(it.pid()).orElse(null) } } catch (_: UnsupportedOperationException) { null }

/**
 * Waits until a shell that a command was typed into has nothing running any more. j3 does not hear the end of such a command: it asks whether
 * the shell [isBusy]. The command has [beginMs] to begin, and has ended when the shell is found quiet twice.
 */
internal suspend fun awaitQuietShell(beginMs: Long = 10_000, stepMs: Long = 2_000, isBusy: () -> Boolean) {
  var waited = 0L
  while (!isBusy()) {
    if (waited >= beginMs) return
    delay(stepMs)
    waited += stepMs
  }
  var quiet = 0
  while (quiet < 2) {
    delay(stepMs)
    quiet = if (isBusy()) 0 else quiet + 1
  }
}
