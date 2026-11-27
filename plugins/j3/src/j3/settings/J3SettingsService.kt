package j3.settings

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

private val LOG = logger<J3SettingsService>()

/** The app's one [J3Settings]. Reads and writes happen off the UI thread, one after the other. */
@Service(Service.Level.APP)
class J3SettingsService(private val scope: CoroutineScope) {
  private val settings = J3Settings()
  private val disk = Dispatchers.IO.limitedParallelism(1)

  init {
    onDisk("read") { settings.load() }
  }

  val notify: StateFlow<NotifySettings> get() = settings.notify

  /** In memory at once. The file follows. */
  fun setNotify(value: NotifySettings) {
    settings.set(value)
    onDisk("written") { settings.save() }
  }

  private fun onDisk(what: String, work: () -> Unit) {
    scope.launch(disk) {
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

  companion object {
    fun getInstance(): J3SettingsService = service()
  }
}
