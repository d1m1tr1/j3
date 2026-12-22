package j3.ui

import com.intellij.diagnostic.LoadingState
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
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
import com.intellij.util.concurrency.ThreadingAssertions
import j3.ui.kit.LiveMotion
import j3.ui.kit.MotionSetting
import j3.ui.kit.SystemSignals
import j3.ui.kit.motionAllowed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.plus
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

private val LOG = logger<MotionService>()

/** A failure that is not the system's to tell: a cancellation or the platform's control flow goes on up. */
private fun rethrowControl(e: Throwable) {
  if (e is com.intellij.openapi.diagnostic.ControlFlowException || e is kotlinx.coroutines.CancellationException) throw e
}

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

  init {
    // Read again once the watch stands: a change between the first read and the watch is not lost. A read that
    // fails here leaves no watch behind.
    try {
      signals.value = source.read()
    }
    catch (e: Throwable) {
      watching.close()
      throw e
    }
  }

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
    rethrowControl(e)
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
      rethrowControl(e)
      warnOnce("j3 motion: macOS Reduce motion is not heard; motion follows the platform only", e)
      null
    }
    val simple = try {
      simplified.subscribe(post)
    }
    catch (e: Throwable) {
      // Nothing is left half set up: the observer goes too.
      closed.set(true)
      native?.close()
      throw e
    }
    return AutoCloseable {
      if (closed.compareAndSet(false, true)) {
        try {
          native?.close()
        }
        finally {
          simple.close()
        }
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
    rethrowControl(e)
    false
  }

  /**
   * Subscribes at once when the app's components are loaded, else when the app has started; the platform calls
   * [onChange] once on subscription, so what changed in between is read then.
   */
  override fun subscribe(onChange: () -> Unit): AutoCloseable {
    val parent = Disposer.newDisposable("j3 motion: simple UI")
    if (LoadingState.COMPONENTS_LOADED.isOccurred) DrawUtil.subscribeSimplifiedUI(parent) { onChange() }
    else {
      val connection = ApplicationManager.getApplication().messageBus.connect(parent)
      connection.subscribe(com.intellij.ide.AppLifecycleListener.TOPIC, object : com.intellij.ide.AppLifecycleListener {
        override fun appStarted() {
          connection.disconnect()
          if (!Disposer.isDisposed(parent)) DrawUtil.subscribeSimplifiedUI(parent) { onChange() }
        }
      })
    }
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
    return NativeWatch(
      onMain = { Foundation.executeOnMainThread(true, false, it) },
      make = { Foundation.invoke(cls, "new").toLong() },
      listen = { Foundation.invoke(center(), "addObserver:selector:name:object:", ID(it), Foundation.createSelector(SELECTOR), Foundation.nsString(NOTICE), ID.NIL) },
      drop = {
        try {
          Foundation.invoke(center(), "removeObserver:", ID(it))
        }
        finally {
          Foundation.invoke(ID(it), "release")
        }
      },
      callbacks = callbacks,
      warn = { what, e -> LOG.warn(what, e) },
    ).observe(onChange)
  }

  private fun center(): ID = Foundation.invoke(NSWorkspace.getInstance(), "notificationCenter")
}

/**
 * The life of one native observer, apart from the native calls so that tests can hold it. On the main thread
 * ([onMain]) it makes the observer ([make], which returns its address), keeps its callback in [callbacks] and has it
 * listen ([listen]); then it calls [onChange] once, so a change between the first read and now is not lost. A failure
 * there takes the callback out, lets the observer go ([drop]) and is told to [warn]. A close before that cancels it; a
 * close after it takes the callback out and lets the observer go on the main thread. A call after a close is dropped.
 */
internal class NativeWatch(
  private val onMain: (Runnable) -> Unit,
  private val make: () -> Long,
  private val listen: (Long) -> Unit,
  private val drop: (Long) -> Unit,
  private val callbacks: MutableMap<Long, () -> Unit>,
  private val warn: (String, Throwable) -> Unit,
) {
  private var closed = false
  private var observer: Long? = null

  fun observe(onChange: () -> Unit): AutoCloseable {
    onMain(Runnable {
      val made = synchronized(this) {
        if (closed) return@Runnable
        var made: Long? = null
        try {
          made = make()
          callbacks[made] = { if (!isClosed()) onChange() }
          listen(made)
          observer = made
          made
        }
        catch (e: Throwable) {
          // Nothing half made is kept, whatever ended the registration.
          if (made != null) {
            callbacks.remove(made)
            try {
              drop(made)
            }
            catch (dropped: Throwable) {
              rethrowControl(dropped)
            }
          }
          rethrowControl(e)
          warn("j3 motion: macOS Reduce motion is not heard; motion follows the platform only", e)
          null
        }
      }
      if (made != null && !isClosed()) onChange()
    })
    return AutoCloseable {
      val gone = synchronized(this) {
        closed = true
        observer.also { observer = null }
      } ?: return@AutoCloseable
      callbacks.remove(gone)
      onMain(Runnable { drop(gone) })
    }
  }

  private fun isClosed(): Boolean = synchronized(this) { closed }
}

/**
 * The app's one owner of motion: the system's signals ([MacMotionSignals]), the policy ([system]) with the user's
 * setting from Settings, and the one shared ticker ([motion]). Until the settings file is read, the setting is System.
 */
@Service(Service.Level.APP)
class MotionService(scope: CoroutineScope) : Disposable {
  private val setting: StateFlow<MotionSetting> =
    j3.settings.J3SettingsService.getInstance().values.map { it.motion }.stateIn(scope, SharingStarted.Eagerly, j3.settings.J3SettingsService.getInstance().values.value.motion)

  val system: MotionSystem = MotionSystem(MacMotionSignals(), setting, scope)

  private val onUi: CoroutineScope = scope + Dispatchers.EDT + ModalityState.any().asContextElement()

  /** The one shared ticker of the app's live marks, on the UI thread in any modality: a modal dialog does not stop it. */
  val motion: LiveMotion =
    LiveMotion(
      j3.ui.kit.SwingTickTimer,
      checkThread = ThreadingAssertions::assertEventDispatchThread,
      report = { LOG.warn("j3 motion: a listener of the ticker failed", it) },
    )

  /** What the rings of Swing labels move by ([j3.ui.kit.liveRing]). */
  val swing: j3.ui.kit.SwingMotion = j3.ui.kit.SwingMotion(motion, system.allowed, onUi)

  /** The user's choice, kept in Settings. */
  fun choose(value: MotionSetting) {
    j3.settings.J3SettingsService.getInstance().change { it.copy(motion = value) }
  }

  override fun dispose() {
    motion.close()
    system.close()
  }

  companion object {
    fun getInstance(): MotionService = service()

    /** The motion of the app's Swing labels; null in unit tests and with no app, where they are still. */
    fun swingOrNull(): j3.ui.kit.SwingMotion? =
      com.intellij.openapi.application.ApplicationManager.getApplication()?.takeUnless { it.isUnitTestMode }?.let { getInstance().swing }
  }
}
