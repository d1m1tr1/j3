package j3

import j3.agents.agentPath
import j3.agents.loginShell
import j3.agents.resolveCommand
import j3.agents.withAgentPath
import j3.settings.programFolder
import j3.settings.programFolderFirst
import j3.settings.programProblem
import j3.settings.signInStart
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

/** What j3 does on Windows and Linux, with the system given to it: these run on any system. */
class PortabilityTest {
  @Test
  fun `on Windows a program is found by the extensions of PATHEXT, in their order, and needs no mode bits`(@TempDir dir: Path) {
    val first = Files.createDirectories(dir.resolve("first"))
    val second = Files.createDirectories(dir.resolve("second"))
    Files.writeString(second.resolve("claude.cmd"), "@echo off\r\n")
    Files.writeString(second.resolve("claude.exe"), "MZ")
    Files.writeString(first.resolve("npx"), "#!/bin/sh\n")
    val path = "$first;$second"
    assertEquals(second.resolve("claude.exe").toString(), resolveCommand("claude", path, windows = true, pathExt = ".EXE;.CMD"))
    assertEquals(second.resolve("claude.cmd").toString(), resolveCommand("claude", path, windows = true, pathExt = ".cmd;.exe"))
    assertEquals(second.resolve("claude.cmd").toString(), resolveCommand("claude.cmd", path, windows = true, pathExt = ".EXE;.CMD"))
    // A file with no extension is not a program on Windows.
    assertNull(resolveCommand("npx", path, windows = true, pathExt = ".EXE;.CMD"))
    // With no PATHEXT, the extensions Windows gives by default.
    assertEquals(second.resolve("claude.exe").toString(), resolveCommand("claude", path, windows = true, pathExt = null))
  }

  @Test
  fun `the agents' PATH on Windows keeps its drive folders, takes ~ local bin, and has one PATH`() {
    val app = "C:\\Windows\\system32;relative;;C:\\Users\\me\\AppData\\Roaming\\npm;\\\\server\\tools"
    assertEquals("C:\\Windows\\system32;C:\\Users\\me\\AppData\\Roaming\\npm;\\\\server\\tools;C:\\Users\\me\\.local\\bin",
                 agentPath(null, app, "C:\\Users\\me\\", windows = true) { true })
    val env = withAgentPath(mapOf("Path" to "C:\\bin", "OTHER" to "x"), null, "C:\\Users\\me", windows = true) { false }
    assertEquals(mapOf("PATH" to "C:\\bin", "OTHER" to "x"), env)
  }

  @Test
  fun `the agents' PATH elsewhere is as it was`() {
    assertEquals("/usr/bin:/Users/me/.local/bin:/Users/me/.opencode/bin:/opt/homebrew/bin:/usr/local/bin", agentPath("/usr/bin", "relative:/usr/bin", "/Users/me/", windows = false) { true })
  }

  @Test
  fun `the login shell is SHELL, else the system's own, and Windows has none`() {
    assertEquals("/bin/bash", loginShell(mapOf("SHELL" to "/bin/bash"), windows = false, mac = false))
    assertEquals("/bin/zsh", loginShell(emptyMap(), windows = false, mac = true))
    assertEquals("/bin/sh", loginShell(emptyMap(), windows = false, mac = false))
    assertEquals("/bin/sh", loginShell(mapOf("SHELL" to "bash"), windows = false, mac = false))
    assertNull(loginShell(mapOf("SHELL" to "/usr/bin/bash"), windows = true, mac = false))
  }

  @Test
  fun `a sign-in on Windows finds its program by PATHEXT in a Path of drive folders`(@TempDir dir: Path) {
    Files.writeString(dir.resolve("codex.cmd"), "@echo off\r\n")
    val start = signInStart(listOf("codex", "login"), mapOf("Path" to "$dir"), "C:\\Users\\me", windows = true, pathExt = ".EXE;.CMD")
    assertEquals(listOf(dir.resolve("codex.cmd").toString(), "login"), start?.argv)
  }

  @Test
  fun `a file for its owner alone asks for POSIX permissions only where the disk has them`(@TempDir dir: Path) {
    assertArrayEquals(emptyArray<Any>(), ownerOnly(folder = false, posix = false))
    assertArrayEquals(emptyArray<Any>(), ownerOnly(folder = true, posix = false))
    assertEquals(PosixFilePermissions.fromString("rw-------"), ownerOnly(folder = false, posix = true).single().value())
    assertEquals(PosixFilePermissions.fromString("rwx------"), ownerOnly(folder = true, posix = true).single().value())
    // What the disk of this run has: a file is made with it on any system.
    Files.createTempFile(dir, "a", ".tmp", *ownerOnly(dir, folder = false))
    Files.createTempDirectory(dir, "b", *ownerOnly(dir, folder = true))
  }

  @Test
  fun `a program located on Windows is a drive path, and its folder goes first on the Path`() {
    assertEquals("C:\\Users\\me\\claude.exe was not found.", programProblem("C:\\Users\\me\\claude.exe", windows = true))
    assertEquals("Give the whole path of the program.", programProblem("claude.exe", windows = true))
    // A share as the file picker writes it, with `/`, and as Windows writes it.
    assertEquals("//server/share/claude.exe was not found.", programProblem("//server/share/claude.exe", windows = true))
    assertEquals("//server/share/bin", programFolder("//server/share/bin/claude.exe", windows = true))
    assertEquals("C:\\Users\\me\\bin", programFolder("C:\\Users\\me\\bin\\claude.exe", windows = true))
    assertEquals("/usr/local/bin", programFolder("/usr/local/bin/claude", windows = false))
    assertEquals("C:\\", programFolder("C:\\claude.exe", windows = true))
    assertEquals("/", programFolder("/claude", windows = false))
    assertEquals(mapOf("PATH" to "C:\\x;C:\\bin", "A" to "1"),
                 programFolderFirst(mapOf("Path" to "C:\\bin;C:\\x", "A" to "1"), "C:\\x", windows = true))
    assertEquals(mapOf("PATH" to "/x:/bin"), programFolderFirst(mapOf("PATH" to "/bin:/x"), "/x", windows = false))
  }
}
