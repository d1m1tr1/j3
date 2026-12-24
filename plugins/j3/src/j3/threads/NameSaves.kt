package j3.threads

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The names that the user gives threads, for all windows of the app: those of one thread are saved in the order they were given in, so the
 * last one stays. [scope] is the app's. A name that was given is saved also when all is closed meanwhile. [write] saves a name and gives the
 * thread as it is then, null when nothing changed; it throws when the disk refuses. [saved] is told of the new name.
 */
class NameSaves(private val scope: CoroutineScope, private val write: (id: String, name: String) -> J3Thread?, private val saved: (J3Thread) -> Unit) {
  private class Save(val name: String) { lateinit var job: Job }

  /** The save that each thread was given last, until it is over. Guarded by itself. */
  private val last = HashMap<String, Save>()

  /** The name that was given last to the thread [id] and is not saved yet, as it was typed; null when none waits. */
  fun waiting(id: String): String? = synchronized(last) { last[id]?.name }

  /** Saves [name] for the thread [id] after those that wait. [failed] when the disk refuses. */
  @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  fun save(id: String, name: String, failed: () -> Unit): Job = synchronized(last) {
    val before = last[id]?.job
    val save = Save(name)
    last[id] = save
    // Begun and brought to its end also when the scope ends before its turn.
    save.job = scope.launch(Dispatchers.IO, CoroutineStart.ATOMIC) {
      withContext(NonCancellable) {
        before?.join()
        try { write(id, name)?.let(saved) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
          com.intellij.diagnostic.rethrowControlFlowException(e)
          failed()
        }
        finally {
          synchronized(last) { if (last[id] === save) last.remove(id) }
        }
      }
    }
    save.job
  }
}
