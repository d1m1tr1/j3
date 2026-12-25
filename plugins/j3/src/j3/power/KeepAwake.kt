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
 * Whether [thread] has work that a sleeping computer would stop: a running turn, a command or a subagent in the background, or a wait
 * for GitHub. A turn that waits for the user is none, nor is a thread that waits for a limit to end.
 */
internal fun worksNow(thread: J3Thread): Boolean =
  thread.state == ThreadState.WORKING || thread.live.commands + thread.live.subagents > 0 || thread.waits.any { it.outcome == null }

/** The lock of a system on its sleep. It ends with j3, whatever ends j3. Called from one coroutine at a time, off the UI thread. */
internal interface AwakeLock {
  /** Holds it from now on, or goes on holding it. False: this system does not let j3 do this. */
  fun take(): Boolean

  /** Lets go of it. Nothing when it is not held. */
  fun release()
}

/** Holds [lock] while [works] and for [afterMs] after it, when the user has it [on]. */
internal class KeepAwake(
  scope: CoroutineScope, on: Flow<Boolean>, works: Flow<Boolean>, private val lock: AwakeLock,
  private val afterMs: Long = AWAKE_AFTER_MS, private val againMs: Long = AWAKE_AGAIN_MS,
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
          works.distinctUntilChanged().collectLatest { now ->
            if (now) {
              first = false
              while (!_cannot.value && take()) delay(againMs)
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
internal class ProjectRuns {
  private val _count = MutableStateFlow(0)
  val count: StateFlow<Int> = _count

  /** A command began. What is given back says its end; a second call does nothing. */
  fun began(): () -> Unit {
    val ended = AtomicBoolean()
    _count.update { it + 1 }
    return { if (ended.compareAndSet(false, true)) _count.update { it - 1 } }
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
      val store = j3.sessions.ThreadSessions.getInstance().store
      // A thread changes many times in a second while it works.
      val works = combine(store.revision.sample(LOOK_MS), runs.count) { _, running -> running > 0 || store.list().any(::worksNow) }
      val awake = KeepAwake(scope, settings.values.map { it.keepAwake }, works, awakeLock())
      scope.launch { awake.cannot.collect { _cannot.value = it } }
    }
  }

  companion object {
    private const val LOOK_MS = 500L

    fun getInstance(): KeepAwakeService = service()
  }
}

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
