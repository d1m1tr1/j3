package j3.agents

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** What j3 does on Windows for an install (#113), with what Windows would say given to it: these run on any system. */
class WindowsPathTest {
  private val local = "C:\\Users\\me\\AppData\\Local"

  @Test
  fun `the PATH of the registry is the system's and then the user's, with the variables filled in`() {
    val said = mapOf(true to "%SystemRoot%\\system32;%NOT_THERE%\\x;", false to "%localappdata%\\agy\\bin")
    assertEquals("C:\\Windows\\system32;%NOT_THERE%\\x;$local\\agy\\bin", windowsPathNow(mapOf("SystemRoot" to "C:\\Windows", "LOCALAPPDATA" to local)) { said[it] })
    assertEquals("D:\\x", windowsPathNow(emptyMap()) { if (it) null else "D:\\x" })
    assertNull(windowsPathNow(emptyMap()) { null })
    assertNull(windowsPathNow(emptyMap()) { "" })
  }

  @Test
  fun `a program is found where the maker's installer put it, before the PATH has its folder`() {
    val packages = "$local\\Microsoft\\WinGet\\Packages"
    val folders = windowsInstallFolders("$local\\") { asked ->
      assertEquals(packages, asked)
      listOf("Anthropic.ClaudeCode_Microsoft.Winget.Source_8wekyb3d8bbwe", "Anthropic.Claude_x", "Other.App_y")
    }
    val all = listOf("$local\\Programs\\OpenAI\\Codex\\bin", "$local\\agy\\bin", "$packages\\Anthropic.ClaudeCode_Microsoft.Winget.Source_8wekyb3d8bbwe")
    assertEquals(all, folders)
    val path = agentPath(null, "C:\\Windows", "C:\\Users\\me", windows = true, local = local) { it in all || it.endsWith(".local\\bin") }
    assertEquals("C:\\Windows;C:\\Users\\me\\.local\\bin;${all[0]};${all[1]}", path)
    // The environment of an agent has them too, whatever the letters of the name.
    val env = withAgentPath(mapOf("Path" to "C:\\Windows", "LocalAppData" to local), "D:\\new", "C:\\Users\\me", windows = true) { it == all[1] }
    assertEquals("D:\\new;C:\\Windows;${all[1]}", env["PATH"])
    assertNull(env["Path"])
  }

  @Test
  fun `the folder of WinGet's programs is read from the disk, and one that is not there has none`(@TempDir dir: Path) {
    assertEquals(2, windowsInstallFolders("$dir/none").size)
  }

  @Test
  fun `WinGet is there when its name is, also as a mark that is no file`(@TempDir dir: Path) {
    assertFalse(hasWinGet(mapOf("PATH" to "$dir")))
    // The mark of the system cannot be opened as a file: here a link that leads nowhere.
    Files.createSymbolicLink(dir.resolve("winget.exe"), dir.resolve("nothing"))
    assertTrue(hasWinGet(mapOf("PATH" to "$dir")))
    assertFalse(hasWinGet(emptyMap()))
  }

  @Test
  fun `the maker's line goes to PowerShell or cmd word for word`() {
    val env = mapOf("SYSTEMROOT" to "D:\\Win")
    val shell = "D:\\Win\\System32\\WindowsPowerShell\\v1.0\\powershell.exe"
    val cmd = listOf("D:\\Win\\System32\\cmd.exe", "/d", "/c")
    fun argv(id: String, at: Int) = windowsInstallArgv(waysFor(id, ToolsHere("windows", false, emptySet(), false, true, 24, powershell = true, winget = true)).offered[at], env)
    assertEquals(listOf(shell, "-NoLogo", "-NoProfile", "-Command", "irm https://claude.ai/install.ps1 | iex"), argv("claude", 0))
    assertEquals(cmd + listOf("winget", "install", "Anthropic.ClaudeCode"), argv("claude", 1))
    assertEquals(cmd + listOf("npm", "install", "-g", "@anthropic-ai/claude-code@latest"), argv("claude", 2))
    // One argument in quotes: Windows gets the quotes back, because of the blanks in it.
    assertEquals(cmd + listOf("powershell", "-ExecutionPolicy", "ByPass", "-c", "irm https://chatgpt.com/codex/install.ps1 | iex"), argv("codex", 0))
    assertEquals("C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\powershell.exe", windowsPowerShell(emptyMap()))
  }

  @Test
  fun `a program of Windows is a native one, and a script of npm is none`(@TempDir dir: Path) {
    fun script(bytes: ByteArray): Boolean {
      val file = Files.write(dir.resolve("agy"), bytes)
      file.toFile().setExecutable(true)
      return (findProgram("antigravity", mapOf("PATH" to "$dir"), "$file") as ProgramFound.There).program.script
    }
    assertFalse(script("MZ\u0000\u0000rest".encodeToByteArray()))
    assertTrue(script("@echo off".encodeToByteArray()))
    assertTrue(script("M".encodeToByteArray()))
  }
}
