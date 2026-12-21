package j3.ui

import com.intellij.diagnostic.LoadingState
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.SystemInfoRt
import com.intellij.ui.DrawUtil
import com.intellij.ui.mac.foundation.Foundation
import com.intellij.ui.mac.foundation.ID
import com.intellij.ui.mac.foundation.NSWorkspace
import com.intellij.ui.mac.foundation.Selector
import j3.ui.kit.MotionSetting
import j3.ui.kit.SystemSignals
import j3.ui.kit.motionAllowed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

private val LOG = logger<MotionService>()

/** The seam between j3 and the system: what macOS and the platform say about motion now, and a way to hear changes. */
interface MotionSignalsSource {
  fun read(): SystemSignals

  /** Calls [onChange] on the UI thread after each change, until the returned handle is closed. */
  fun watch(onChange: () -> Unit): AutoCloseable
}

/**
 * Whether live marks may move ([allowed]): the user's [setting] with what [source] says, read at start and again on
 * each change it reports. [close] stops the watching.
 */
class MotionSystem(private val source: MotionSignalsSource, setting: StateFlow<MotionSetting>, scope: CoroutineScope) : AutoCloseable {
  private val signals = MutableStateFlow(source.read())
  private val watching = source.watch { signals.value = source.read() }

  val allowed: StateFlow<Boolean> =
    combine(setting, signals, ::motionAllowed).stateIn(scope, SharingStarted.Eagerly, motionAllowed(setting.value, signals.value))

  /** What the system says now. */
  val now: SystemSignals get() = signals.value

  override fun close() {
    watching.close()
  }
}

/** macOS Reduce motion, read and heard through the Objective-C runtime. Tests give a fake. */
internal interface ReduceMotionNative {
  fun read(): Boolean

  /** Calls [onChange] on any thread after each change, until the returned handle is closed. */
  fun observe(onChange: () -> Unit): AutoCloseable
}

/** The platform's simple UI (power save, a remote session, `ui.simplified`). Tests give a fake. */
internal interface SimplifiedUiSignal {
  fun read(): Boolean

  /** Calls [onChange] on any thread after each change, until the returned handle is closed. */
  fun subscribe(onChange: () -> Unit): AutoCloseable
}

/**
 * The system's signals in the app: macOS Reduce motion on macOS only ([isMac]), and the platform's simple UI. Each
 * change goes to the UI thread ([toUi]). A failure of the macOS part reads as no Reduce motion and is logged once
 * ([warn]); the simple UI still counts.
 */
internal class MacMotionSignals(
  private val isMac: Boolean = SystemInfoRt.isMac,
  private val reduce: ReduceMotionNative = FoundationReduceMotion,
  private val simplified: SimplifiedUiSignal = PlatformSimplifiedUi,
  private val toUi: (Runnable) -> Unit = { ApplicationManager.getApplication().invokeLater(it, ModalityState.any()) },
  private val warn: (String, Throwable) -> Unit = { what, e -> LOG.warn(what, e) },
) : MotionSignalsSource {
  private val warned = AtomicBoolean()

  override fun read(): SystemSignals = SystemSignals(reduceMotion = isMac && readReduce(), simplifiedUi = simplified.read())

  private fun readReduce(): Boolean = try {
    reduce.read()
  }
  catch (e: Throwable) {
    warnOnce("j3 motion: macOS Reduce motion was not read; motion follows the platform only", e)
    false
  }

  override fun watch(onChange: () -> Unit): AutoCloseable {
    val closed = AtomicBoolean()
    val post = { if (!closed.get()) toUi(Runnable { if (!closed.get()) onChange() }) }
    val native = if (!isMac) null
    else try {
      reduce.observe(post)
    }
    catch (e: Throwable) {
      warnOnce("j3 motion: macOS Reduce motion is not heard; motion follows the platform only", e)
      null
    }
    val simple = simplified.subscribe(post)
    return AutoCloseable {
      if (closed.compareAndSet(false, true)) {
        native?.close()
        simple.close()
      }
    }
  }

  private fun warnOnce(what: String, e: Throwable) {
    if (warned.compareAndSet(false, true)) warn(what, e)
  }
}

/** The platform's simple UI: [DrawUtil.isSimplifiedUI], heard with [DrawUtil.subscribeSimplifiedUI] once the app has loaded. */
internal object PlatformSimplifiedUi : SimplifiedUiSignal {
  override fun read(): Boolean = try {
    DrawUtil.isSimplifiedUI()
  }
  catch (e: Throwable) {
    false
  }

  override fun subscribe(onChange: () -> Unit): AutoCloseable {
    if (!LoadingState.COMPONENTS_LOADED.isOccurred) return AutoCloseable {}
    val parent = Disposer.newDisposable("j3 motion: simple UI")
    DrawUtil.subscribeSimplifiedUI(parent) { onChange() }
    return AutoCloseable { Disposer.dispose(parent) }
  }
}

/**
 * macOS Reduce motion through the Objective-C runtime: `NSWorkspace.accessibilityDisplayShouldReduceMotion`, heard as
 * `NSWorkspaceAccessibilityDisplayOptionsDidChangeNotification` on the workspace's own notification centre (not the
 * default centre). One observer class, `J3MotionObserver`, is registered once per process; each watch makes one
 * observer of it and keeps it until it is closed.
 */
internal object FoundationReduceMotion : ReduceMotionNative {
  private const val CLASS_NAME = "J3MotionObserver"
  private const val NOTICE = "NSWorkspaceAccessibilityDisplayOptionsDidChangeNotification"
  private const val SELECTOR = "motionChanged:"

  /** The callbacks of the observers alive now, by the observer's address. */
  private val callbacks = ConcurrentHashMap<Long, () -> Unit>()

  private val observerClass: ID by lazy(::registerClass)

  override fun read(): Boolean {
    val pool = Foundation.NSAutoreleasePool()
    try {
      // A BOOL comes back in the low byte of the register.
      return (Foundation.invoke(NSWorkspace.getInstance(), "accessibilityDisplayShouldReduceMotion").toLong() and 0xFF) != 0L
    }
    finally {
      pool.drain()
    }
  }

  private fun registerClass(): ID {
    val known = Foundation.getObjcClass(CLASS_NAME)
    if (!Foundation.isNil(known)) return known
    val cls = Foundation.allocateObjcClassPair(Foundation.getObjcClass("NSObject"), CLASS_NAME)
    check(!Foundation.isNil(cls)) { "the class $CLASS_NAME was not made" }
    val handle = Foundation.callback(this, "motionChanged", ID::class.java, Selector::class.java, ID::class.java)
    check(Foundation.addMethod(cls, Foundation.createSelector(SELECTOR), handle, "v@:@")) { "the method $SELECTOR was not added" }
    Foundation.registerObjcClassPair(cls)
    return cls
  }

  @Suppress("unused", "UNUSED_PARAMETER")
  private fun motionChanged(self: ID, selector: Selector, notification: ID) {
    callbacks[self.toLong()]?.invoke()
  }

  override fun observe(onChange: () -> Unit): AutoCloseable {
    val cls = observerClass
    val registration = Registration()
    Foundation.executeOnMainThread(true, false) {
      synchronized(registration) {
        if (registration.closed) return@synchronized
        try {
          val observer = Foundation.invoke(cls, "new")
          callbacks[observer.toLong()] = { if (!registration.closed) onChange() }
          Foundation.invoke(center(), "addObserver:selector:name:object:", observer, Foundation.createSelector(SELECTOR), Foundation.nsString(NOTICE), ID.NIL)
          registration.observer = observer
        }
        catch (e: Throwable) {
          LOG.warn("j3 motion: macOS Reduce motion is not heard", e)
        }
      }
    }
    return AutoCloseable {
      val observer = synchronized(registration) {
        registration.closed = true
        registration.observer.also { registration.observer = null }
      } ?: return@AutoCloseable
      callbacks.remove(observer.toLong())
      Foundation.executeOnMainThread(true, false) {
        Foundation.invoke(center(), "removeObserver:", observer)
        Foundation.invoke(observer, "release")
      }
    }
  }

  private fun center(): ID = Foundation.invoke(NSWorkspace.getInstance(), "notificationCenter")

  private class Registration {
    var closed = false
    var observer: ID? = null
  }
}

/**
 * The app's one owner of motion: the system's signals ([MacMotionSignals]) and the policy ([system]) with the user's
 * setting from Settings. Until the settings file is read, the setting is System.
 */
@Service(Service.Level.APP)
class MotionService(scope: CoroutineScope) : Disposable {
  private val setting: StateFlow<MotionSetting> =
    j3.settings.J3SettingsService.getInstance().values.map { it.motion }.stateIn(scope, SharingStarted.Eagerly, j3.settings.J3SettingsService.getInstance().values.value.motion)

  val system: MotionSystem = MotionSystem(MacMotionSignals(), setting, scope)

  /** The user's choice, kept in Settings. */
  fun choose(value: MotionSetting) {
    j3.settings.J3SettingsService.getInstance().change { it.copy(motion = value) }
  }

  override fun dispose() {
    system.close()
  }

  companion object {
    fun getInstance(): MotionService = service()
  }
}
