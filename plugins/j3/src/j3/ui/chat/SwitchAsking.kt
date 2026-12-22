package j3.ui.chat

import j3.agents.AgentDefinition
import j3.sessions.SwitchResult
import j3.sessions.ThreadSession
import j3.sessions.switchWord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

private val LOG = com.intellij.openapi.diagnostic.Logger.getInstance(SwitchAsking::class.java)

/**
 * One question before a change of the agent of [session], from its opening to its answer. It follows what is so while it
 * is open: the work, the mode, the notes, what goes, and the agent as the settings have it ([find]). Nothing stops and
 * nothing changes before [press], and a press counts only for what was on screen.
 */
internal class SwitchAsking(private val session: ThreadSession, private val find: () -> AgentDefinition?, private val name: String, private val scope: CoroutineScope) {
  private val _question = MutableStateFlow<SwitchQuestion?>(null)

  /** What the question says now; null until it was looked at once. */
  val question: StateFlow<SwitchQuestion?> = _question
  private val _pressed = MutableStateFlow(false)

  /** The user pressed Switch, and the session looks whether all is as it was shown. */
  val pressed: StateFlow<Boolean> = _pressed

  /** The question is over: it was cancelled, or the change began, or there is nothing to change any more. */
  val over = CompletableDeferred<Unit>()

  /**
   * What came of it: null when the user cancelled and when the thread is gone. [SwitchResult.LookAgain] when the change
   * was given up after the window was gone: the user has to be asked again.
   */
  val result = CompletableDeferred<SwitchResult?>()

  init {
    // A scope that is cancelled can answer no press: its question is over at once, also while its window still shows.
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
      try { over.await() } finally { if (!over.isCompleted) ends(null) }
    }
  }

  private val looking = Mutex()
  private var ran = SwitchRan.NOTHING
  private var agent: AgentDefinition? = null

  /** Looks at what is so. False when the question is over by that. Reads files: not for the UI thread. */
  suspend fun look(): Boolean = looking.withLock {
    if (over.isCompleted) return false
    val to = find() ?: return ends(SwitchResult.Refused(switchWord("fit.gone", name)))
    val (seen, refused) = session.switchLook(to) ?: return ends(null)
    if (refused != null) return ends(refused)
    if (seen == null) return ends(null)
    ran = ranBy(seen, ran)
    agent = to
    _question.value = switchQuestion(to, seen, ran)
    true
  }

  /** Looks again each time the work changes, and every [followMs] for all else, until the question is over. */
  suspend fun follow() {
    while (!over.isCompleted) {
      withTimeoutOrNull(followMs) { session.liveWork.drop(1).first() }
      look()
    }
  }

  /** How often the open question looks at what does not announce its change (the notes, the settings), in milliseconds. */
  internal var followMs = 500L

  /** The user pressed Switch while [shown] was on screen. A second press, and one after the end, does nothing. */
  fun press(shown: SwitchQuestion) {
    if (over.isCompleted || !_pressed.compareAndSet(false, true)) return
    scope.launch {
      val to = agent?.takeIf { j3.sessions.identityOf(it) == shown.seen.to }
      val came = try { if (to == null) SwitchResult.LookAgain else session.switchAgent(to, shown.seen, onReserved = { over.complete(Unit) }) }
      catch (e: CancellationException) { throw e }
      catch (e: Exception) {
        LOG.warn("j3: a change of agent failed (${e.javaClass.simpleName})")
        SwitchResult.LookAgain
      }
      // Something is not as it was shown, and nothing was touched: the question stays, and says what is so now.
      if (came == SwitchResult.LookAgain && !over.isCompleted) {
        look()
        _pressed.value = false
      }
      // Also when the window was closed meanwhile: whoever asked waits for an answer.
      if (came != SwitchResult.LookAgain || over.isCompleted) ends(came)
    }
  }

  fun cancel() {
    // After a press the change is on its way: a key that comes late does not take it back.
    if (!_pressed.value) ends(null)
  }

  /** The window is gone. Without a press that is a cancel; after one the change goes on, and [result] says what came of it. */
  fun gone() {
    if (_pressed.value) over.complete(Unit) else ends(null)
  }

  private fun ends(came: SwitchResult?): Boolean {
    result.complete(came)
    over.complete(Unit)
    return false
  }
}
