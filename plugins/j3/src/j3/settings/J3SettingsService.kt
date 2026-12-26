package j3.settings

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement

private val LOG = logger<J3SettingsService>()

/** The app's one [J3Settings]. */
@Service(Service.Level.APP)
class J3SettingsService(private val scope: CoroutineScope) {
  private val settings = BackgroundSettings(
    scope, J3Settings(notice = { LOG.warn("j3 settings: $it") }),
    // Whoever makes a worktree asks no service where: the folder is kept where the worktrees are made.
    onValues = {
      j3.worktrees.WorktreeRoot.configured = it.worktrees.root
      j3.worktrees.WorktreeRoot.prefix = it.worktrees.branchPrefix
      j3.agents.AgentDefinitions.useCustom(it.customAgents)
      // The programs the user located: first on the PATH of that agent's probe and sessions.
      j3.agents.AgentDefinitions.programs = it.agentPrograms
    },
  )

  val notify: StateFlow<NotifySettings> get() = settings.notify

  val values: StateFlow<SettingsValues> get() = settings.values

  /** What the user is told once at start about a settings file that was set aside or blocked; null when the file was fine. See [BackgroundSettings.notice]. */
  val notice: String? get() = settings.notice

  /** True from a failed write of the settings file until a write succeeds. */
  val lastSaveFailed: Boolean get() = settings.lastSaveFailed

  /** Why the last write failed, while [lastSaveFailed] is true. */
  val lastSaveReason: String? get() = settings.lastSaveReason

  suspend fun loaded(): NotifySettings = settings.loaded()

  /** The settings once the file was read. */
  suspend fun loadedValues(): SettingsValues = settings.loadedValues()

  /** The settings file was read. */
  val isLoaded: Boolean get() = settings.isLoaded

  fun setNotify(value: NotifySettings) = settings.setNotify(value)

  /** In memory at once. The file follows. */
  fun change(how: (SettingsValues) -> SettingsValues) = settings.change(how)

  /** Whether this run is the first of a new installation. Known once the settings were read. */
  val firstStart: Boolean get() = settings.firstStart

  /** Runs [action] on the UI thread, also in a modal window, once the settings file was read. */
  fun whenLoaded(action: () -> Unit) {
    scope.launch {
      settings.loaded()
      withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) { action() }
    }
  }

  companion object {
    fun getInstance(): J3SettingsService = service()
  }
}

/**
 * [settings] with its reads and writes off the UI thread, one after the other. The file is read when this is made.
 * [beforeLoad] runs before the file is read. [onValues] is told the settings once they are read, and at every
 * change before the change is written.
 */
class BackgroundSettings(
  private val scope: CoroutineScope, private val settings: J3Settings, private val beforeLoad: () -> Unit = {},
  private val onValues: (SettingsValues) -> Unit = {},
) {

  // Declared before `loading`, which starts a coroutine that uses it.
  private val disk = Dispatchers.IO.limitedParallelism(1)

  /** One telling at a time, so the last one told is the newest. */
  private val telling = Any()

  /** What the user is told once at start about a settings file that could not be read; null when it was read. Set when the file was read. */
  @Volatile
  var notice: String? = null
    private set

  /** True from a write of the settings file that failed until a write that succeeds. */
  @Volatile
  var lastSaveFailed = false
    private set

  /** Why the last write failed, while [lastSaveFailed] is true. */
  @Volatile
  var lastSaveReason: String? = null
    private set

  /** As [J3Settings.firstStart]. */
  val firstStart: Boolean get() = settings.firstStart

  private val loading = onDisk("read") {
    beforeLoad()
    settings.load()
    notice = when {
      settings.keptAside -> "Your settings could not be read. j3 kept them as settings.json.bad and started with the defaults."
      settings.isBlocked -> "Your settings could not be read, and j3 could not move them aside. It uses the defaults and writes no settings in this run."
      else -> null
    }
    tell()
  }

  private fun tell() = synchronized(telling) { onValues(settings.values.value) }

  /** The settings once the file was read. For a decision that must not be made on the defaults by accident. */
  suspend fun loaded(): NotifySettings = loadedValues().notify

  /** The file was read, or reading it failed: nothing more comes from it. */
  val isLoaded: Boolean get() = loading.isCompleted

  suspend fun loadedValues(): SettingsValues {
    loading.join()
    return settings.values.value
  }

  val notify: StateFlow<NotifySettings> get() = settings.notify

  val values: StateFlow<SettingsValues> get() = settings.values

  /** In memory at once. The file follows. */
  fun setNotify(value: NotifySettings) = change { it.copy(notify = value) }

  /** In memory at once. The file follows. */
  fun change(how: (SettingsValues) -> SettingsValues) {
    settings.change(how)
    tell()
    lastWrite = onDisk("written") {
      // A write takes in what another j3 wrote into the file meanwhile. Then, and only then, there is news: also
      // when the write failed after that, for the settings in memory are the new ones all the same.
      val before = settings.values.value
      try {
        settings.save()
        if (settings.isBlocked) failedToSave("the settings file could not be read and was not moved aside") else savedWell()
      }
      catch (e: Exception) {
        com.intellij.diagnostic.rethrowControlFlowException(e)
        failedToSave(e.localizedMessage ?: e.javaClass.simpleName)
        throw e
      }
      finally {
        if (settings.values.value != before) tell()
      }
    }
  }

  private fun failedToSave(reason: String) {
    lastSaveReason = reason
    lastSaveFailed = true
  }

  private fun savedWell() {
    lastSaveFailed = false
    lastSaveReason = null
  }

  @Volatile
  private var lastWrite: kotlinx.coroutines.Job? = null

  /** For tests: waits until the change made last is in the file. */
  internal suspend fun awaitWritten() {
    lastWrite?.join()
  }

  private fun onDisk(what: String, work: () -> Unit) = scope.launch(disk) {
    try {
      work()
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (e: Exception) {
      LOG.warn("j3 settings could not be $what", e)
    }
  }
}
