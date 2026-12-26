package j3.ui.web

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS

/** Whether Chromium's sandbox can work on this system, and whether the processes of the pages are in it. */
class BrowserSandboxTest {
  private fun linux(vararg files: Pair<String, String>) = linuxSandbox { mapOf(*files)[it] }
  private val limits = "/proc/sys/kernel/apparmor_restrict_unprivileged_userns"
  private val label = "/proc/self/attr/current"

  @Test
  fun `Linux without a limit on user namespaces can keep the sandbox`() {
    assertEquals(LinuxSandbox.WORKS, linux())
    assertEquals(LinuxSandbox.WORKS, linux(limits to "0\n", label to "unconfined\n"))
    assertEquals(LinuxSandbox.WORKS, linux("/proc/sys/kernel/unprivileged_userns_clone" to "1\n", "/proc/sys/user/max_user_namespaces" to "31000\n"))
  }

  @Test
  fun `Ubuntu's limit stops it until a profile names j3`() {
    assertEquals(LinuxSandbox.NEEDS_PROFILE, linux(limits to "1\n", label to "unconfined\n"))
    assertEquals(LinuxSandbox.NEEDS_PROFILE, linux(limits to "1\n"))
    assertEquals(LinuxSandbox.WORKS, linux(limits to "1\n", label to "/home/x/j3/bin/j3 (unconfined)\n"))
    // Started from a program that has a profile of its own, with the limits of that one.
    assertEquals(LinuxSandbox.NEEDS_PROFILE, linux(limits to "1\n", label to "snap.code.code (enforce)\n"))
  }

  @Test
  fun `a system that allows no user namespaces has no sandbox`() {
    assertEquals(LinuxSandbox.OFF, linux("/proc/sys/kernel/unprivileged_userns_clone" to "0\n"))
    assertEquals(LinuxSandbox.OFF, linux("/proc/sys/user/max_user_namespaces" to "0\n", limits to "1\n"))
  }

  private fun page(vararg args: String, closed: Boolean? = true) = BrowserProcess(args.toList(), closed)

  @Test
  fun `the pages are safe when a renderer runs and every process keeps the rules`() {
    val gpu = page("j3.exe", "--type=gpu-process", closed = null)
    assertTrue(pagesAreSafe(listOf(gpu, page("j3.exe", "--type=renderer", "--lang=en"))))
    assertFalse(pagesAreSafe(listOf(gpu)))
    assertFalse(pagesAreSafe(emptyList()))
    assertFalse(pagesAreSafe(listOf(page("j3.exe", "--type=renderer", closed = false))))
    // What could not be asked is no proof.
    assertFalse(pagesAreSafe(listOf(page("j3.exe", "--type=renderer", closed = null))))
    for (bad in listOf("--no-sandbox", "--no-sandbox=1", "--remote-debugging-port=9222", "--remote-debugging-pipe", "--disable-gpu-sandbox"))
      assertFalse(pagesAreSafe(listOf(page("j3.exe", "--type=utility", bad), page("j3.exe", "--type=renderer"))), bad)
  }

  @Test
  fun `the seccomp filter of a page is read from what Linux says of it`() {
    assertEquals(true, seccompOn("Name:\tjcef_helper\nSeccomp:\t2\nSeccomp_filters:\t3\n"))
    assertEquals(false, seccompOn("Name:\tjcef_helper\nSeccomp:\t0\n"))
    assertEquals(null, seccompOn("Name:\tjcef_helper\n"))
  }

  @Test
  fun `a command line of Windows is parted into its words`() {
    assertEquals(listOf("C:\\Program Files\\j3\\bin\\j3.exe", "--type=renderer", "--a=b c", ""),
                 windowsWords("\"C:\\Program Files\\j3\\bin\\j3.exe\" --type=renderer  --a=\"b c\" \"\""))
    assertEquals(listOf("a\\", "b\"c", "d\\\\e"), windowsWords("\"a\\\\\" b\\\"c d\\\\e"))
    assertEquals(emptyList<String>(), windowsWords("  "))
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `Windows tells the words and the rights of a process`() {
    val process = ProcessBuilder("cmd", "/d", "/c", "ping -n 20 127.0.0.1 >nul").start()
    try {
      val seen = windowsProcess(process.pid())
      assertTrue(seen != null && "/d" in seen.args, seen.toString())
      // An ordinary program is in no sandbox.
      assertEquals(false, seen!!.closed)
    }
    finally {
      process.descendants().forEach { it.destroyForcibly() }
      process.destroyForcibly()
    }
  }

  @Test
  fun `a process of Linux tells its words, also when Chromium has written them as one`() {
    val words = listOf("/home/me/j3/jcef_helper", "--type=renderer", "--lang=en-US")
    assertEquals(words, linuxWords(words.joinToString("\u0000", postfix = "\u0000")))
    assertEquals(words, linuxWords(words.joinToString(" ") + "  \u0000"))
    assertEquals(emptyList<String>(), linuxWords(""))
    // A process of a page that was started with a word that opens Chromium is seen in the long form too.
    assertFalse(pagesAreSafe(listOf(BrowserProcess(linuxWords("/j3/jcef_helper --type=renderer --no-sandbox"), true))))
    assertTrue(pagesAreSafe(listOf(BrowserProcess(linuxWords("/j3/jcef_helper --type=zygote --no-zygote-sandbox"), false), BrowserProcess(linuxWords("/j3/jcef_helper --type=renderer"), true))))
  }
}
