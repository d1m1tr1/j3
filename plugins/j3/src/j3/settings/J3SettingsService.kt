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
  private val settings = BackgroundSettings(scope, J3Settings(notice = { LOG.warn("j3 settings: $it") }))

  val notify: StateFlow<NotifySettings> get() = settings.notify

  suspend fun loaded(): NotifySettings = settings.loaded()

  fun setNotify(value: NotifySettings) = settings.setNotify(value)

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
 * [beforeLoad] runs before the file is read.
 */
class BackgroundSettings(private val scope: CoroutineScope, private val settings: J3Settings, private val beforeLoad: () -> Unit = {}) {

  // Declared before `loading`, which starts a coroutine that uses it.
  private val disk = Dispatchers.IO.limitedParallelism(1)

  private val loading = onDisk("read") {
    beforeLoad()
    settings.load()
  }

  /** The settings once the file was read. For a decision that must not be made on the defaults by accident. */
  suspend fun loaded(): NotifySettings {
    loading.join()
    return settings.notify.value
  }

  val notify: StateFlow<NotifySettings> get() = settings.notify

  /** In memory at once. The file follows. */
  fun setNotify(value: NotifySettings) {
    settings.set(value)
    onDisk("written") { settings.save() }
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
