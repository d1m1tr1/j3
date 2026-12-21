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

  private class FakeNative(val fails: Boolean = false, var on: Boolean = false) : ReduceMotionNative {
    var observers = 0
    var closed = 0
    var listener: (() -> Unit)? = null

    override fun read(): Boolean = if (fails) error("no runtime") else on

    override fun observe(onChange: () -> Unit): AutoCloseable {
      if (fails) error("no class")
      observers++
      listener = onChange
      return AutoCloseable { closed++ }
    }
  }

  private class FakeSimple(var on: Boolean = false) : SimplifiedUiSignal {
    var listener: (() -> Unit)? = null
    var closed = 0

    override fun read(): Boolean = on

    override fun subscribe(onChange: () -> Unit): AutoCloseable {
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
}
