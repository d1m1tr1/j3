package j3.usage

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import j3.sessions.ThreadSessions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch

private val LOG = logger<ContinueAtResetService>()

/**
 * Looks every half minute, and when a thread changes, whether a thread the user asked to continue at reset is due.
 * It only works while j3 is running. All it knows is in the threads themselves.
 */
@OptIn(FlowPreview::class)
@Service(Service.Level.APP)
class ContinueAtResetService(private val scope: CoroutineScope) {
  private val sessions = ThreadSessions.getInstance()
  private val scheduler = ContinueAtReset(
    sessions.store, // Read from the file at each look, not as kept: a removal a moment ago counts.
    hidden = { j3.projects.hiddenByRemoval(it.projectPath, j3.projects.RemovedProjects().list().toSet()) },
  ) { threadId, asFound, dropped ->
    // Only into a thread that is idle at this very moment: a message of the user's own goes first, and alone.
    // A thread that is being deleted gets nothing.
    (sessions.getOrNull(threadId)?.submitIfIdle(CONTINUE, asFound, dropped) ?: false).also { LOG.info("j3 continue at reset: thread $threadId, sent=$it") }
  }

  init {
    scope.launch(Dispatchers.IO) {
      while (true) {
        look()
        delay(EVERY_MS)
      }
    }
    scope.launch(Dispatchers.IO) { sessions.store.revision.sample(1_000).collect { look() } }
  }

  private fun look() {
    try {
      scheduler.tick()
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (e: Exception) {
      LOG.warn("j3 continue at reset: could not look", e)
    }
  }

  companion object {
    private const val EVERY_MS = 30_000L
    fun getInstance(): ContinueAtResetService = service()
  }
}
