package j3.ui

import j3.ui.kit.MotionSetting
import j3.ui.kit.SystemSignals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MotionSystemTest {
  private class FakeSource(var signals: SystemSignals = SystemSignals(false, false)) : MotionSignalsSource {
    var listener: (() -> Unit)? = null
    var closed = 0

    override fun read(): SystemSignals = signals

    override fun watch(onChange: () -> Unit): AutoCloseable {
      listener = onChange
      return AutoCloseable { closed++; listener = null }
    }
  }

  @Test
  fun `a change of Reduce motion reaches allowed`() {
    val scope = TestScope()
    val source = FakeSource()
    val system = MotionSystem(source, MutableStateFlow(MotionSetting.SYSTEM), scope.backgroundScope)
    scope.runCurrent()
    assertTrue(system.allowed.value)
    source.signals = SystemSignals(reduceMotion = true, simplifiedUi = false)
    source.listener!!.invoke()
    scope.runCurrent()
    assertFalse(system.allowed.value)
    source.signals = SystemSignals(reduceMotion = false, simplifiedUi = false)
    source.listener!!.invoke()
    scope.runCurrent()
    assertTrue(system.allowed.value)
  }

  @Test
  fun `a change of the setting reaches allowed, and On wins`() {
    val scope = TestScope()
    val setting = MutableStateFlow(MotionSetting.SYSTEM)
    val system = MotionSystem(FakeSource(SystemSignals(reduceMotion = true, simplifiedUi = true)), setting, scope.backgroundScope)
    scope.runCurrent()
    assertFalse(system.allowed.value)
    setting.value = MotionSetting.ON
    scope.runCurrent()
    assertTrue(system.allowed.value)
    setting.value = MotionSetting.OFF
    scope.runCurrent()
    assertFalse(system.allowed.value)
  }

  @Test
  fun `closing the system stops watching`() {
    val scope = TestScope()
    val source = FakeSource()
    val system = MotionSystem(source, MutableStateFlow(MotionSetting.SYSTEM), scope.backgroundScope)
    system.close()
    assertEquals(1, source.closed)
    assertEquals(null, source.listener)
  }

  private class FakeNative(val fails: Boolean = false, var on: Boolean = false, val observeFails: Boolean = fails, val closeFails: Boolean = false) : ReduceMotionNative {
    var observers = 0
    var closed = 0
    var listener: (() -> Unit)? = null

    override fun read(): Boolean = if (fails) error("no runtime") else on

    override fun observe(onChange: () -> Unit): AutoCloseable {
      if (observeFails) error("no class")
      observers++
      listener = onChange
      return AutoCloseable { closed++; if (closeFails) error("no runtime") }
    }
  }

  private class FakeSimple(var on: Boolean = false, val fails: Boolean = false) : SimplifiedUiSignal {
    var listener: (() -> Unit)? = null
    var closed = 0

    override fun read(): Boolean = on

    override fun subscribe(onChange: () -> Unit): AutoCloseable {
      if (fails) error("not loaded")
      listener = onChange
      return AutoCloseable { closed++ }
    }
  }

  @Test
  fun `off macOS Reduce motion reads false and watch registers no observer`() {
    val native = FakeNative(on = true)
    val signals = MacMotionSignals(isMac = false, reduce = native, simplified = FakeSimple(), toUi = { it.run() }, warn = { _, _ -> error("no warning") })
    assertEquals(SystemSignals(reduceMotion = false, simplifiedUi = false), signals.read())
    signals.watch {}.close()
    assertEquals(0, native.observers)
  }

  @Test
  fun `on macOS both signals are read and heard on the UI thread, and close ends both`() {
    val native = FakeNative(on = true)
    val simple = FakeSimple(on = true)
    val posted = ArrayList<Runnable>()
    val signals = MacMotionSignals(isMac = true, reduce = native, simplified = simple, toUi = { posted += it }, warn = { _, _ -> error("no warning") })
    assertEquals(SystemSignals(reduceMotion = true, simplifiedUi = true), signals.read())
    var heard = 0
    val watch = signals.watch { heard++ }
    native.listener!!.invoke()
    simple.listener!!.invoke()
    assertEquals(0, heard, "nothing is called off the UI thread")
    posted.forEach { it.run() }
    assertEquals(2, heard)
    native.listener!!.invoke()
    watch.close()
    posted.last().run()
    assertEquals(2, heard, "a late call after close is dropped")
    watch.close()
    assertEquals(1, native.closed)
    assertEquals(1, simple.closed)
  }

  @Test
  fun `an observer that fails to register leaves motion as System says without Reduce motion and logs once`() {
    val warnings = ArrayList<String>()
    val simple = FakeSimple()
    val signals = MacMotionSignals(isMac = true, reduce = FakeNative(fails = true), simplified = simple, toUi = { it.run() }, warn = { what, _ -> warnings += what })
    val scope = TestScope()
    val system = MotionSystem(signals, MutableStateFlow(MotionSetting.SYSTEM), scope.backgroundScope)
    scope.runCurrent()
    assertTrue(system.allowed.value)
    assertEquals(SystemSignals(reduceMotion = false, simplifiedUi = false), system.now)
    // The simple UI is still heard.
    simple.on = true
    simple.listener!!.invoke()
    scope.runCurrent()
    assertFalse(system.allowed.value)
    assertEquals(1, warnings.size, "$warnings")
    system.close()
  }

  @Test
  fun `Codex on e4a1dbf7b52b - the signals are read again once the watch stands, so a change in between is not lost`() {
    val scope = TestScope()
    var reads = 0
    val source = object : MotionSignalsSource {
      override fun read(): SystemSignals = SystemSignals(reduceMotion = reads++ > 0, simplifiedUi = false)
      override fun watch(onChange: () -> Unit): AutoCloseable = AutoCloseable {}
    }
    val system = MotionSystem(source, MutableStateFlow(MotionSetting.SYSTEM), scope.backgroundScope)
    scope.runCurrent()
    assertTrue(system.now.reduceMotion)
    assertFalse(system.allowed.value)
  }

  @Test
  fun `Codex on e4a1dbf7b52b - an observer that fails to register after a good read keeps Reduce motion and logs once`() {
    val warnings = ArrayList<String>()
    val signals = MacMotionSignals(isMac = true, reduce = FakeNative(on = true, observeFails = true), simplified = FakeSimple(), toUi = { it.run() }, warn = { what, _ -> warnings += what })
    val scope = TestScope()
    val system = MotionSystem(signals, MutableStateFlow(MotionSetting.SYSTEM), scope.backgroundScope)
    scope.runCurrent()
    assertTrue(system.now.reduceMotion)
    assertFalse(system.allowed.value)
    assertEquals(1, warnings.size, "$warnings")
    system.close()
  }

  @Test
  fun `Codex on e4a1dbf7b52b - a platform subscription that fails leaves no observer, and a close that fails still ends the other`() {
    val native = FakeNative()
    val failing = MacMotionSignals(isMac = true, reduce = native, simplified = FakeSimple(fails = true), toUi = { it.run() }, warn = { _, _ -> })
    assertTrue(runCatching { failing.watch {} }.isFailure)
    assertEquals(1, native.closed, "the observer went with the failure")
    val broken = FakeNative(closeFails = true)
    val simple = FakeSimple()
    val signals = MacMotionSignals(isMac = true, reduce = broken, simplified = simple, toUi = { it.run() }, warn = { _, _ -> })
    val watch = signals.watch {}
    assertTrue(runCatching { watch.close() }.isFailure)
    assertEquals(1, simple.closed, "the platform's subscription ended anyway")
  }

  @Test
  fun `Codex on e4a1dbf7b52b - a cancellation is not taken for a failure of the system`() {
    val cancelled = object : ReduceMotionNative {
      override fun read(): Boolean = throw kotlinx.coroutines.CancellationException("cancelled")
      override fun observe(onChange: () -> Unit): AutoCloseable = AutoCloseable {}
    }
    val signals = MacMotionSignals(isMac = true, reduce = cancelled, simplified = FakeSimple(), toUi = { it.run() }, warn = { _, _ -> error("no warning") })
    assertTrue(runCatching { signals.read() }.exceptionOrNull() is kotlinx.coroutines.CancellationException)
  }

  /** A native watch whose main thread is a queue the test runs. */
  private class NativeRig(val failListen: Boolean = false) {
    val main = ArrayList<Runnable>()
    val callbacks = HashMap<Long, () -> Unit>()
    val made = ArrayList<Long>()
    val listening = ArrayList<Long>()
    val dropped = ArrayList<Long>()
    val warnings = ArrayList<String>()
    val watch = NativeWatch(
      onMain = { main += it },
      make = { (100L + made.size).also { made += it } },
      listen = { if (failListen) error("no centre") else listening += it },
      drop = { dropped += it; listening -= it },
      callbacks = callbacks,
      warn = { what, _ -> warnings += what },
    )

    fun runMain() {
      while (main.isNotEmpty()) main.removeAt(0).run()
    }
  }

  @Test
  fun `Codex on e4a1dbf7b52b - a native observer is made and heard on the main thread, read once more, and let go on close`() {
    val rig = NativeRig()
    var heard = 0
    val handle = rig.watch.observe { heard++ }
    assertEquals(emptyList<Long>(), rig.made, "nothing is made off the main thread")
    rig.runMain()
    assertEquals(listOf(100L), rig.listening)
    assertEquals(1, heard, "read once more when the observer stands")
    rig.callbacks[100L]!!.invoke()
    assertEquals(2, heard)
    val late = rig.callbacks[100L]!!
    handle.close()
    assertTrue(rig.callbacks.isEmpty())
    rig.runMain()
    assertEquals(listOf(100L), rig.dropped)
    assertEquals(emptyList<Long>(), rig.listening)
    late()
    assertEquals(2, heard, "a late call after close is dropped")
    handle.close()
    rig.runMain()
    assertEquals(listOf(100L), rig.dropped, "a second close does nothing")
  }

  @Test
  fun `Codex on e4a1dbf7b52b - a close before the observer is made cancels it`() {
    val rig = NativeRig()
    var heard = 0
    rig.watch.observe { heard++ }.close()
    rig.runMain()
    assertEquals(emptyList<Long>(), rig.made)
    assertEquals(0, heard)
  }

  @Test
  fun `Codex on e4a1dbf7b52b - an observer that fails to listen is let go and its callback taken out`() {
    val rig = NativeRig(failListen = true)
    var heard = 0
    rig.watch.observe { heard++ }
    rig.runMain()
    assertEquals(listOf(100L), rig.dropped)
    assertTrue(rig.callbacks.isEmpty())
    assertEquals(1, rig.warnings.size)
    assertEquals(0, heard)
  }

  @Test
  fun `Codex on 36fa3b6e85b2 - a second read that fails leaves no watch behind`() {
    val scope = TestScope()
    var reads = 0
    var closed = 0
    val source = object : MotionSignalsSource {
      override fun read(): SystemSignals = if (reads++ == 0) SystemSignals(false, false) else throw kotlinx.coroutines.CancellationException("cancelled")
      override fun watch(onChange: () -> Unit): AutoCloseable = AutoCloseable { closed++ }
    }
    assertTrue(runCatching { MotionSystem(source, MutableStateFlow(MotionSetting.SYSTEM), scope.backgroundScope) }.isFailure)
    assertEquals(1, closed)
  }

  @Test
  fun `Codex on 36fa3b6e85b2 - an observer whose listening is cancelled is still let go`() {
    val main = ArrayList<Runnable>()
    val callbacks = HashMap<Long, () -> Unit>()
    val dropped = ArrayList<Long>()
    val watch = NativeWatch(
      onMain = { main += it },
      make = { 7L },
      listen = { throw kotlinx.coroutines.CancellationException("cancelled") },
      drop = { dropped += it },
      callbacks = callbacks,
      warn = { _, _ -> error("a cancellation is no warning") },
    )
    watch.observe {}
    assertTrue(runCatching { main.removeAt(0).run() }.exceptionOrNull() is kotlinx.coroutines.CancellationException)
    assertEquals(listOf(7L), dropped)
    assertTrue(callbacks.isEmpty())
  }
}
