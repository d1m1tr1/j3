package j3.ui.panel

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS

/** Files dropped on a terminal of Windows: quoted as the shell that runs there reads it. */
class WindowsDropsTest {
  @Test
  fun `a project's command with && goes through cmd in the PowerShell of Windows, and nowhere else`() {
    val old = listOf("C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\powershell.exe", "-NoExit")
    assertEquals("cmd /d /s /c 'npm install && npm test'", projectCommandLine("npm install && npm test", old, windows = true))
    assertEquals("cmd /d /s /c 'echo \"a b\" || echo it''s'", projectCommandLine("echo \"a b\" || echo it's", old, windows = true))
    assertEquals("npm test", projectCommandLine("npm test", old, windows = true))
    for (shell in listOf(listOf("pwsh.exe"), listOf("cmd.exe"), listOf("C:\\Program Files\\Git\\bin\\bash.exe"), null)) assertEquals("a && b", projectCommandLine("a && b", shell, windows = true))
    assertEquals("a && b", projectCommandLine("a && b", listOf("powershell"), windows = false))
  }

  @Test
  fun `the shell is known by its program, and one that is not known gets nothing`() {
    fun quotes(vararg command: String) = shellQuotes(command.toList(), windows = true)
    assertEquals(ShellQuotes.POWERSHELL, quotes("powershell.exe"))
    assertEquals(ShellQuotes.POWERSHELL, quotes("C:\\Program Files\\PowerShell\\7\\pwsh.exe", "-NoExit"))
    assertEquals(ShellQuotes.CMD, quotes("C:\\WINDOWS\\system32\\cmd.exe"))
    assertEquals(ShellQuotes.UNIX, quotes("C:\\Program Files\\Git\\bin\\bash.exe", "-l"))
    // The shell of another system in this one: a path of Windows is none there.
    assertNull(quotes("C:\\Windows\\System32\\bash.exe"))
    assertNull(quotes("bash.exe"))
    assertNull(quotes("wsl.exe"))
    assertNull(quotes("C:\\nu\\nu.exe"))
    assertNull(shellQuotes(null, windows = true))
    assertEquals(ShellQuotes.UNIX, shellQuotes(listOf("/bin/zsh"), windows = false))
    assertEquals(ShellQuotes.UNIX, shellQuotes(null, windows = false))
  }

  @Test
  fun `each shell gets the names in its own quotes, with a space after each`() {
    val names = listOf("C:\\a b\\it's.txt", "\\\\server\\share\\x")
    assertEquals("'C:\\a b\\it''s.txt' '\\\\server\\share\\x' ", windowsShellPaths(names, ShellQuotes.POWERSHELL))
    assertEquals("\"C:\\a b\\it's.txt\" \"\\\\server\\share\\x\" ", windowsShellPaths(names, ShellQuotes.CMD))
    assertEquals("'C:/a b/it'\\''s.txt' '//server/share/x' ", windowsShellPaths(names, ShellQuotes.UNIX))
    // PowerShell takes the quotes of a text program for its own.
    assertEquals("'C:\\\u2019\u2019; calc \u2018\u2018' ", windowsShellPaths(listOf("C:\\\u2019; calc \u2018"), ShellQuotes.POWERSHELL))
    assertEquals("\"C:\\a & b ^ (c)\" ", windowsShellPaths(listOf("C:/a & b ^ (c)"), ShellQuotes.CMD))
    assertEquals("\"C:\\\" ", windowsShellPaths(listOf("C:\\"), ShellQuotes.CMD))
  }

  @Test
  fun `a name that a shell reads as something else is refused with the whole drop, and Enter is never typed`() {
    for (quotes in ShellQuotes.entries) {
      for (bad in listOf("C:\\a\nb", "C:\\a\rb", "C:\\a\u001bb", "C:\\a\"b", "a.txt", "C:a")) assertNull(windowsShellPaths(listOf("C:\\good", bad), quotes), "$quotes $bad")
      assertNull(windowsShellPaths(emptyList(), quotes))
      assertFalse(windowsShellPaths(listOf("C:\\good"), quotes)!!.any { it == '\n' || it == '\r' })
    }
    assertNull(windowsShellPaths(listOf("C:\\%PATH%\\a"), ShellQuotes.CMD))
    assertEquals("'C:\\%PATH%\\a' ", windowsShellPaths(listOf("C:\\%PATH%\\a"), ShellQuotes.POWERSHELL))
  }

  @Test
  fun `an open quote is seen as each shell reads it`() {
    for (open in listOf("echo \"", "echo 'a", "echo \"a`\"", "echo `", "echo \"it's", "echo \u2018a")) assertTrue(quoteOpen(open, ShellQuotes.POWERSHELL), open)
    for (closed in listOf("", "dir C:\\", "echo 'C:\\'", "echo \"a``\"", "echo 'it''s'", "echo \"it's\"")) assertFalse(quoteOpen(closed, ShellQuotes.POWERSHELL), closed)
    for (open in listOf("echo \"", "echo ^", "echo \"a^\" \"")) assertTrue(quoteOpen(open, ShellQuotes.CMD), open)
    for (closed in listOf("", "dir C:\\", "echo it's", "echo \"a^\"", "echo ^^")) assertFalse(quoteOpen(closed, ShellQuotes.CMD), closed)
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `on Windows PowerShell and cmd read back each path as one word`() {
    val names = listOf("C:\\a b", "C:\\it's", "C:\\a & b", "C:\\\$(calc)", "C:\\\u2019x\u2018", "C:\\a;b", "C:\\(c)")
    val said = ProcessBuilder("powershell.exe", "-NoProfile", "-Command", "[Console]::OutputEncoding = [Text.Encoding]::UTF8; foreach (\$a in @(" +
                              names.joinToString(",") { windowsShellPaths(listOf(it), ShellQuotes.POWERSHELL)!!.trim() } + ")) { [Console]::Out.WriteLine(\$a) }").redirectErrorStream(true).start()
    assertEquals(names, said.inputStream.bufferedReader(Charsets.UTF_8).readLines())
    val plain = names.filter { name -> name.all { it.code < 128 } }
    for (name in plain) {
      val cmd = ProcessBuilder("cmd.exe", "/d", "/s", "/c", "\"for %a in (${windowsShellPaths(listOf(name), ShellQuotes.CMD)!!.trim()}) do @echo %a\"").redirectErrorStream(true).start()
      assertEquals("\"$name\"", cmd.inputStream.bufferedReader().readText().trim())
    }
  }
}
