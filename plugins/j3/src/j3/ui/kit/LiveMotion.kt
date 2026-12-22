package j3.ui.kit

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableLongStateOf
import kotlinx.coroutines.CoroutineScope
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

/** Runs a tick once, [after] some ms, on the ticker's thread, unless it is closed first. */
fun interface TickTimer {
  fun after(ms: Long, tick: () -> Unit): AutoCloseable
}

/** A [TickTimer] on Swing's own timer queue. A tick costs a third of what a coroutine on the UI dispatcher does. */
object SwingTickTimer : TickTimer {
  override fun after(ms: Long, tick: () -> Unit): AutoCloseable {
    val timer = javax.swing.Timer(ms.toInt()) { tick() }.apply { isRepeats = false }
    timer.start()
    return AutoCloseable { timer.stop() }
  }
}

/** A [TickTimer] in [scope]: tests give one on their own scheduler. */
class CoroutineTickTimer(private val scope: CoroutineScope) : TickTimer {
  override fun after(ms: Long, tick: () -> Unit): AutoCloseable {
    val job = scope.launch {
      delay(ms)
      tick()
    }
    return AutoCloseable { job.cancel() }
  }
}

/** What a mark that holds the ticker does: a ring turns, a dot pulses. */
enum class MarkMotion { Spin, Pulse }

/**
 * The one shared ticker of live marks (lead's Ruling 2, board #74). While at least one mark subscribes, it writes
 * [phaseMs] each time a mark that holds it looks different, and never between: [KitMotion.SPIN_STEPS] times a second
 * while a ring turns, and with dots alone only the few steps of their ease ([PULSE_LOOKS]), not while the
 * pulse holds. Every write is a frame of the whole window, and a frame is what motion costs (#74, 2026-12-22). At zero
 * subscribers nothing is waited for: 0 % CPU.
 *
 * [phaseMs] is the time since the ticker first ran, modulo the common cycle of the turn and the pulse. Marks read it
 * only inside a layer or a draw, so a tick recomposes nothing. When the ticker starts again, the phase goes on from
 * where it stopped, so no mark jumps.
 *
 * [subscribe], [onTick] and [Subscription.close] are called on one thread only ([checkThread]: the UI thread in the
 * app). The [timer] ticks on that thread too.
 */
class LiveMotion(
  private val timer: TickTimer,
  private val clock: MotionClock = SystemMotionClock,
  private val checkThread: () -> Unit = {},
  /** Told of a Swing listener that failed, once for each; the ticker and the other listeners go on. */
  private val report: (Throwable) -> Unit = {},
  /** The phase it starts from: a picture draws one chosen moment. */
  startAt: Long = 0L,
  /** The steps of a turn; another number only where `motion-parts` measures one. */
  val spinSteps: Int = KitMotion.SPIN_STEPS,
) : AutoCloseable {
  private val phase = mutableLongStateOf(startAt)

  /** The shared phase, in ms. Read it only inside `graphicsLayer` or a draw. */
  val phaseMs: State<Long> get() = phase

  /** The owner has ended: nothing is waited for any more. Set from any thread. */
  @Volatile
  private var ended = false

  /** The timer that is waited for. Taken out in one step: [close] may come on another thread at any moment. */
  private val pending = java.util.concurrent.atomic.AtomicReference<AutoCloseable?>()
  private var ticking = false
  private var spins = 0
  private var pulses = 0
  private var origin = 0L

  /** When the tick that is waited for is due, on the [clock]. */
  private var due = 0L
  private val listeners = ArrayList<Listener>()

  /** How many times the ticker wrote the phase: for tests and the dev counters. */
  internal var ticks = 0L
    private set

  /** A tick is waited for. Read on the ticker's thread. */
  val running: Boolean get() {
    checkThread()
    return pending.get() != null
  }

  /** How many marks and Swing listeners hold the ticker now. Read on the ticker's thread. */
  val subscribers: Int get() {
    checkThread()
    return spins + pulses
  }

  /** Holds the ticker for a mark that does [motion] until the returned subscription is closed. */
  fun subscribe(motion: MarkMotion = MarkMotion.Spin): Subscription {
    checkThread()
    return hold(motion, null)
  }

  /** Calls [listener] on each tick of a turning ring, and holds the ticker as a subscriber, until the returned subscription is closed. */
  fun onTick(listener: () -> Unit): Subscription {
    checkThread()
    return hold(MarkMotion.Spin, Listener(listener).also { listeners += it })
  }

  private fun hold(motion: MarkMotion, listener: Listener?): Subscription {
    val first = spins + pulses == 0
    if (motion == MarkMotion.Spin) spins++ else pulses++
    when {
      // The end of the tick that runs now waits for the next one.
      ticking -> {}
      first || pending.get() == null -> start()
      // A ring among dots does not wait for the dots' next step.
      motion == MarkMotion.Spin && spins == 1 -> await(0)
    }
    var open = true
    return Subscription {
      checkThread()
      if (!open) return@Subscription
      open = false
      if (listener != null) {
        listener.open = false
        listeners.remove(listener)
      }
      if (motion == MarkMotion.Spin) spins-- else pulses--
      when {
        spins + pulses == 0 -> stop()
        // The dots that are left wait for their own next step, not for the ring's.
        // A step of theirs since the ring's last tick is drawn now.
        motion == MarkMotion.Spin && spins == 0 && !ticking && !ended ->
          await(if (pulseShown(phaseNow()) != pulseShown(phase.longValue)) 0 else untilPulseStep(phaseNow()))
      }
    }
  }

  /** The phase at this moment, also between two ticks, while the ticker runs. */
  internal fun phaseNow(): Long = Math.floorMod(clock.nowMs() - origin, CYCLE_MS)

  /** Ends the ticker for good, with marks that still hold it. A tick that is on its way does nothing. Any thread may ask. */
  override fun close() {
    ended = true
    // A Swing timer and a job are stopped from any thread.
    pending.getAndSet(null)?.close()
  }

  private fun start() {
    if (ended) return
    // The phase goes on from where it stopped.
    origin = clock.nowMs() - phase.longValue
    await(0)
  }

  private fun await(ms: Long) {
    stop()
    due = clock.nowMs() + ms
    pending.set(timer.after(ms, ::tick))
    // The owner may have ended on another thread before this timer was held: it saw nothing to stop.
    if (ended) stop()
  }

  private fun tick() {
    pending.set(null)
    if (ended || spins + pulses == 0) return
    // A timer that is a little early would draw the same look again: it waits for the rest.
    val early = due - clock.nowMs()
    if (early > 0) return await(early)
    ticking = true
    var cancelled: Throwable? = null
    try {
      phase.longValue = phaseNow()
      ticks++
      for (listener in listeners.toTypedArray()) {
        if (!listener.open) continue
        try {
          listener.call()
        }
        catch (e: Throwable) {
          // The control flow goes on up, after the other listeners had their tick.
          if (e is kotlinx.coroutines.CancellationException || e is com.intellij.openapi.diagnostic.ControlFlowException) {
            if (cancelled == null) cancelled = e
            continue
          }
          // Told once per listener, not at each tick.
          if (!listener.reported) {
            listener.reported = true
            report(e)
          }
        }
      }
    }
    finally {
      ticking = false
      // Also when a listener was cancelled: the other marks go on.
      if (!ended && spins + pulses > 0) await(if (spins > 0) untilSpinStep(phase.longValue, spinSteps) else untilPulseStep(phase.longValue))
    }
    cancelled?.let { throw it }
  }

  private fun stop() {
    pending.getAndSet(null)?.close()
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
