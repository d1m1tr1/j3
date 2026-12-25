package j3.power

import com.intellij.openapi.diagnostic.logger
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import java.io.IOException
import java.util.concurrent.TimeUnit

private val LOG = logger<KeepAwake>()

/** The lock of this system. */
internal fun awakeLock(os: String = System.getProperty("os.name").orEmpty()): AwakeLock = when {
  os.startsWith("Mac", ignoreCase = true) -> MacAwakeLock()
  os.startsWith("Windows", ignoreCase = true) -> WindowsAwakeLock()
  os.startsWith("Linux", ignoreCase = true) -> LinuxAwakeLock()
  else -> NoAwakeLock
}

internal object NoAwakeLock : AwakeLock {
  override fun take(): Boolean = false
  override fun release() {}
}

/** Runs [body], a call of the system. Null: the system does not have it. */
private fun <T> native(body: () -> T): T? = try {
  body()
}
catch (e: LinkageError) {
  LOG.warn("j3: the computer cannot be kept awake: ${e.javaClass.simpleName}")
  null
}

@Suppress("FunctionName")
private interface PowerManagement : Library {
  fun IOPMAssertionCreateWithName(type: Pointer, level: Int, name: Pointer, id: IntByReference): Int
  fun IOPMAssertionRelease(id: Int): Int
}

@Suppress("FunctionName")
private interface Strings : Library {
  fun CFStringCreateWithBytes(allocator: Pointer?, bytes: ByteArray, length: Long, encoding: Int, external: Byte): Pointer?
  fun CFRelease(it: Pointer)
}

private const val UTF_8 = 0x08000100
private const val LEVEL_ON = 255

/** macOS: an assertion of the system, which it takes back when the process ends. */
internal class MacAwakeLock : AwakeLock {
  private object Calls {
    val power: PowerManagement = Native.load("IOKit", PowerManagement::class.java)
    val strings: Strings = Native.load("CoreFoundation", Strings::class.java)
  }

  private var held: Int? = null

  override fun take(): Boolean {
    if (held != null) return true
    held = native {
      withString("PreventUserIdleSystemSleep") { type ->
        withString(AWAKE_NAME) { name ->
          val id = IntByReference()
          if (Calls.power.IOPMAssertionCreateWithName(type, LEVEL_ON, name, id) == 0) id.value else null
        }
      }
    }
    return held != null
  }

  override fun release() {
    held?.let { native { Calls.power.IOPMAssertionRelease(it) } }
    held = null
  }

  private fun <T> withString(text: String, body: (Pointer) -> T?): T? {
    val bytes = text.encodeToByteArray()
    val made = Calls.strings.CFStringCreateWithBytes(null, bytes, bytes.size.toLong(), UTF_8, 0) ?: return null
    try {
      return body(made)
    }
    finally {
      Calls.strings.CFRelease(made)
    }
  }
}

@Suppress("FunctionName")
internal interface WindowsPowerApi : StdCallLibrary {
  fun PowerCreateRequest(context: Pointer): Pointer?
  fun PowerSetRequest(request: Pointer, type: Int): Int
  fun PowerClearRequest(request: Pointer, type: Int): Int
  fun CloseHandle(handle: Pointer): Int
}

private const val SYSTEM_REQUIRED = 1
private const val SIMPLE_STRING = 1
/** The size of `REASON_CONTEXT` with pointers of 8 bytes: a version, flags, and a union that is 24 long. */
private const val REASON_CONTEXT = 32L

/**
 * Windows: a power request of the process. A sleep that the user chose ends it, and on battery with modern standby Windows ends it by
 * itself some time after its own sleep timeout: so [take] always makes a new one.
 */
internal class WindowsAwakeLock(private val api: () -> WindowsPowerApi = { Native.load("kernel32", WindowsPowerApi::class.java) }) : AwakeLock {
  private var held: Pointer? = null

  override fun take(): Boolean {
    val before = held
    held = native { request() }
    // The new one first, so that no moment is without.
    if (before != null) native { end(before) }
    return held != null
  }

  override fun release() {
    held?.let { native { end(it) } }
    held = null
  }

  private fun request(): Pointer? {
    val calls = api()
    // Two bytes for each character, and two for the end.
    val words = Memory((AWAKE_NAME.length + 1) * 2L).also { words -> words.clear(); AWAKE_NAME.forEachIndexed { at, char -> words.setShort(at * 2L, char.code.toShort()) } }
    val context = Memory(REASON_CONTEXT).also {
      it.clear()
      it.setInt(4, SIMPLE_STRING)
      it.setPointer(8, words)
    }
    val made = calls.PowerCreateRequest(context)?.takeIf { Pointer.nativeValue(it) != -1L } ?: return null
    java.lang.ref.Reference.reachabilityFence(words)
    if (calls.PowerSetRequest(made, SYSTEM_REQUIRED) != 0) return made
    calls.CloseHandle(made)
    return null
  }

  private fun end(request: Pointer) {
    api().PowerClearRequest(request, SYSTEM_REQUIRED)
    api().CloseHandle(request)
  }
}

/** How long a [LinuxAwakeLock] waits for a refusal of the system. */
private const val REFUSAL_MS = 1_000L

/**
 * Linux: `systemd-inhibit` with a child that ends when its input closes, which it does when j3 ends. Only `idle`: a lock on `sleep` also refuses
 * a sleep that the user asks for (https://systemd.io/INHIBITOR_LOCKS/).
 */
internal class LinuxAwakeLock(private val program: String = "systemd-inhibit") : AwakeLock {
  private var held: Process? = null

  override fun take(): Boolean {
    if (held?.isAlive == true) return true
    held = try {
      ProcessBuilder(program, "--what=idle", "--mode=block", "--who=j3", "--why=$AWAKE_NAME", "cat")
        .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    }
    catch (e: IOException) {
      LOG.info("j3: the computer cannot be kept awake: $program was not started")
      return false
    }
    if (held?.waitFor(REFUSAL_MS, TimeUnit.MILLISECONDS) == true) {
      LOG.info("j3: the computer cannot be kept awake: $program ended with ${held?.exitValue()}")
      held = null
    }
    return held != null
  }

  override fun release() {
    held?.let { process -> try { process.outputStream.close() } catch (_: IOException) { } }
    held = null
  }
}
