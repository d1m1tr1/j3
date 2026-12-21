package j3.ui.kit

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableLongStateOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Where [LiveMotion] reads the time, in ms. Tests give one on their own scheduler. */
fun interface MotionClock {
  fun nowMs(): Long
}

/** The monotonic time of the process, in ms. */
object SystemMotionClock : MotionClock {
  override fun nowMs(): Long = System.nanoTime() / 1_000_000
}

/** A hold on [LiveMotion]. [close] lets it go; a second [close] does nothing. */
fun interface Subscription : AutoCloseable {
  override fun close()
}

/**
 * The one shared ticker of live marks (lead's Ruling 2, board #74). While at least one mark subscribes, one coroutine
 * in [scope] writes [phaseMs] every [KitMotion.TICK_MS] ms (about 30 a second, not every display frame) and calls
 * the Swing listeners of [onTick]. At zero subscribers the coroutine is cancelled at once: nothing runs, at 0 % CPU.
 *
 * [phaseMs] is the time since the ticker first ran, modulo the common cycle of the turn and the pulse. Marks read it
 * only inside a layer or a draw, so a tick recomposes nothing. When the ticker starts again, the phase goes on from
 * where it stopped, so no mark jumps.
 *
 * [subscribe], [onTick] and [Subscription.close] are called on one thread only ([checkThread]: the UI thread in the
 * app). The app's ticker runs on that thread too, in any modality.
 */
class LiveMotion(
  private val scope: CoroutineScope,
  private val clock: MotionClock = SystemMotionClock,
  private val checkThread: () -> Unit = {},
  /** Told of a Swing listener that failed, once for each; the ticker and the other listeners go on. */
  private val report: (Throwable) -> Unit = {},
  /** The phase it starts from: a picture draws one chosen moment. */
  startAt: Long = 0L,
) {
  private val phase = mutableLongStateOf(startAt)

  /** The shared phase, in ms. Read it only inside `graphicsLayer` or a draw. */
  val phaseMs: State<Long> get() = phase

  private var job: Job? = null
  private var holds = 0
  private var origin = 0L
  private val listeners = ArrayList<Listener>()

  /** How many times the ticker wrote the phase: for tests and the dev counters. */
  internal var ticks = 0L
    private set

  /** A ticker coroutine is alive. Read on the ticker's thread. */
  val running: Boolean get() {
    checkThread()
    return job?.isActive == true
  }

  /** How many marks and Swing listeners hold the ticker now. Read on the ticker's thread. */
  val subscribers: Int get() {
    checkThread()
    return holds
  }

  /** Holds the ticker until the returned subscription is closed. */
  fun subscribe(): Subscription {
    checkThread()
    return hold(null)
  }

  /** Calls [listener] on each tick, and holds the ticker as a subscriber, until the returned subscription is closed. */
  fun onTick(listener: () -> Unit): Subscription {
    checkThread()
    return hold(Listener(listener).also { listeners += it })
  }

  private fun hold(listener: Listener?): Subscription {
    holds++
    // A ticker that ended by itself (its scope was cancelled) is started again.
    if (job?.isActive != true) start()
    var open = true
    return Subscription {
      checkThread()
      if (!open) return@Subscription
      open = false
      if (listener != null) {
        listener.open = false
        listeners.remove(listener)
      }
      holds--
      if (holds == 0) stop()
    }
  }

  private fun start() {
    // The phase goes on from where it stopped.
    origin = clock.nowMs() - phase.longValue
    job = scope.launch {
      while (true) {
        phase.longValue = Math.floorMod(clock.nowMs() - origin, CYCLE_MS)
        ticks++
        for (listener in listeners.toTypedArray()) {
          if (!listener.open) continue
          try {
            listener.call()
          }
          catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException || e is com.intellij.openapi.diagnostic.ControlFlowException) throw e
            // Told once per listener, not 30 times a second.
            if (!listener.reported) {
              listener.reported = true
              report(e)
            }
          }
        }
        delay(KitMotion.TICK_MS.toLong())
      }
    }
  }

  private fun stop() {
    job?.cancel()
    job = null
  }

  private class Listener(val call: () -> Unit) {
    var open = true
    var reported = false
  }

  private companion object {
    /** The common cycle of the turn and the pulse, so the phase wraps where both are at their start. */
    const val CYCLE_MS = KitMotion.PULSE_MS.toLong() * KitMotion.SPIN_MS
  }
}
