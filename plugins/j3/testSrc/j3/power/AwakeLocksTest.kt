package j3.power

import com.sun.jna.Pointer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** The lock of each system (#132): the real one of a Mac, and stand-ins for the calls of Windows and the program of Linux. */
class AwakeLocksTest {
  /** The lines of `pmset -g assertions` that are of this process and have j3's name. */
  private fun mine(): List<String> {
    val process = ProcessBuilder("/usr/bin/pmset", "-g", "assertions").redirectErrorStream(true).start()
    return process.inputStream.bufferedReader().readLines().filter { "pid ${ProcessHandle.current().pid()}(" in it && AWAKE_NAME in it }
  }

  @Test
  @EnabledOnOs(OS.MAC)
  fun `a Mac shows the lock by its name, once, and only while it is held`() {
    val lock = awakeLock()
    assertEquals(emptyList<String>(), mine())
    try {
      assertTrue(lock.take())
      assertTrue(lock.take())
      assertTrue(mine().single().contains("PreventUserIdleSystemSleep"), "${mine()}")
    }
    finally {
      lock.release()
    }
    assertEquals(emptyList<String>(), mine())
    lock.release()
  }

  private class Windows(val creates: Boolean = true, val sets: Boolean = true) : WindowsPowerApi {
    val calls = ArrayList<String>()
    private var next = 10L
    override fun PowerCreateRequest(context: Pointer): Pointer? {
      calls += "create ${context.getInt(0)} ${context.getInt(4)} ${context.getPointer(8).getWideStringOf16()}"
      return Pointer(if (creates) ++next else -1L)
    }
    /** Windows writes 2 bytes for each character, whatever system this test runs on. */
    private fun Pointer.getWideStringOf16(): String = generateSequence(0L) { it + 2 }.map { getShort(it).toInt().toChar() }.takeWhile { it != '\u0000' }.joinToString("")
    override fun PowerSetRequest(request: Pointer, type: Int): Int { calls += "set ${Pointer.nativeValue(request)} $type"; return if (sets) 1 else 0 }
    override fun PowerClearRequest(request: Pointer, type: Int): Int { calls += "clear ${Pointer.nativeValue(request)} $type"; return 1 }
    override fun CloseHandle(handle: Pointer): Int { calls += "close ${Pointer.nativeValue(handle)}"; return 1 }
  }

  @Test
  fun `Windows gets a request for the system alone, with its name, and a new one before the old one goes`() {
    val api = Windows()
    val lock = WindowsAwakeLock { api }
    assertTrue(lock.take())
    assertEquals(listOf("create 0 1 $AWAKE_NAME", "set 11 1"), api.calls)
    api.calls.clear()
    assertTrue(lock.take())
    assertEquals(listOf("create 0 1 $AWAKE_NAME", "set 12 1", "clear 11 1", "close 11"), api.calls)
    api.calls.clear()
    lock.release()
    lock.release()
    assertEquals(listOf("clear 12 1", "close 12"), api.calls)
  }

  @Test
  fun `a Windows that refuses is known, and nothing stays open`() {
    assertFalse(WindowsAwakeLock { Windows(creates = false) }.take())
    val api = Windows(sets = false)
    assertFalse(WindowsAwakeLock { api }.take())
    assertEquals("close 11", api.calls.last())
    assertFalse(WindowsAwakeLock { throw UnsatisfiedLinkError("no such call") }.take())
  }

  /** A stand-in for `systemd-inhibit`: it notes its words and runs the child that follows the options, as the real one does. */
  private fun inhibit(dir: Path, body: String): String {
    val file = dir.resolve("systemd-inhibit")
    Files.writeString(file, "#!/bin/sh\nprintf '%s\\n' \"\$@\" > '$dir/words'\necho \$\$ > '$dir/pid'\n$body\n")
    file.toFile().setExecutable(true)
    return "$file"
  }

  @Test
  @DisabledOnOs(OS.WINDOWS)
  fun `Linux holds idle alone, by a child that ends when its input closes`(@TempDir dir: Path) {
    val lock = LinuxAwakeLock(inhibit(dir, "while [ \"\${1#--}\" != \"\$1\" ]; do shift; done\n\"\$@\"\nexit 0"))
    assertTrue(lock.take())
    assertEquals(listOf("--what=idle", "--mode=block", "--who=j3", "--why=$AWAKE_NAME", "cat"), Files.readAllLines(dir.resolve("words")))
    val process = ProcessHandle.of(Files.readString(dir.resolve("pid")).trim().toLong()).orElseThrow()
    assertTrue(process.isAlive)
    // It goes on: no second one is started.
    Files.delete(dir.resolve("words"))
    assertTrue(lock.take())
    assertFalse(Files.exists(dir.resolve("words")))
    lock.release()
    process.onExit().get(10, TimeUnit.SECONDS)
  }

  @Test
  @DisabledOnOs(OS.WINDOWS)
  fun `a Linux without systemd, or one that refuses, cannot`(@TempDir dir: Path) {
    assertFalse(LinuxAwakeLock("$dir/none").take())
    assertFalse(LinuxAwakeLock(inhibit(dir, "exit 1")).take())
    assertFalse(awakeLock("FreeBSD").take())
  }
}
