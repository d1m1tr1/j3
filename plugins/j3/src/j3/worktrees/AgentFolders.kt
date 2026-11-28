package j3.worktrees

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.selects.select

/**
 * Who has a folder now: the starts of agents in it, or a clean-up that removes it. Never both. A session notes
 * the folder before it starts an agent there, and a clean-up takes the folder from its last checks to the end of
 * the removal. A start in a folder that is taken waits. A folder in which an agent starts is not taken.
 * One for the app. A folder is the same under any of its names ([real]).
 */
open class AgentFolders(private val real: (String) -> String = ::realFolder) {
  private val starts = HashMap<String, Int>()
  private val taken = HashMap<String, CompletableDeferred<Unit>>()

  /**
   * Notes that an agent is about to be started in [folder]. Waits while a clean-up has the folder: the folder can
   * be gone after that. What it returns is given to [started] when the start is over.
   *
   * Null when [giveUp] completed during the wait: nothing was noted then. A folder that is free is noted whatever
   * [giveUp] says.
   */
  open suspend fun starting(folder: String, giveUp: Deferred<Unit>? = null): String? {
    val key = real(folder)
    while (true) {
      val busy = synchronized(this) {
        taken[key] ?: run {
          starts.merge(key, 1, Int::plus)
          null
        }
      } ?: return key
      if (giveUp == null) busy.await()
      else if (select { giveUp.onAwait { true }; busy.onAwait { false } }) return null
    }
  }

  /** The start that [starting] noted is over: the agent's session names the folder by now, or no agent runs. */
  fun started(key: String) {
    synchronized(this) { starts.computeIfPresent(key) { _, count -> if (count > 1) count - 1 else null } }
  }

  /**
   * Takes [folder] for a clean-up. Null when an agent is starting in it or another clean-up has it. What it
   * returns is given to [release].
   */
  fun take(folder: String): String? {
    val key = real(folder)
    return synchronized(this) {
      if (key in starts || key in taken) null
      else {
        taken[key] = CompletableDeferred()
        key
      }
    }
  }

  fun release(key: String) {
    synchronized(this) { taken.remove(key) }?.complete(Unit)
  }
}
