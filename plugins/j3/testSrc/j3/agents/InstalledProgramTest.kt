package j3.agents

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

/** Which installed program an agent runs (#90). */
class InstalledProgramTest {
  private fun path(vararg folders: Path) = mapOf("PATH" to folders.joinToString(":"), "HOME" to "/nowhere")

  private fun there(found: ProgramFound): InstalledProgram = (found as ProgramFound.There).program

  /** A file that begins as a program of the system does. It is never started. */
  private fun native(file: Path, vararg magic: Int): Path {
    Files.createDirectories(file.parent)
    Files.write(file, ByteArray(64).also { bytes -> magic.forEachIndexed { k, byte -> bytes[k] = byte.toByte() } })
    return Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"))
  }

  @Test
  fun `the first program on PATH is found, a located one wins`(@TempDir dir: Path) {
    val first = fakeCli(dir.resolve("a"), "claude", "2.1.352")
    fakeCli(dir.resolve("b"), "claude", "2.1.340")
    val own = fakeCli(dir.resolve("own"), "claude", "2.1.330")
    val env = path(dir.resolve("none"), dir.resolve("a"), dir.resolve("b"))
    val found = there(findProgram("claude", env, null))
    assertEquals(first.toString() to false, found.path to found.located)
    assertEquals(FileMark(first.toRealPath().toString(), Files.size(first), Files.getLastModifiedTime(first).toMillis()), found.mark)
    val located = there(findProgram("claude", env, own.toString()))
    assertEquals(own.toString() to true, located.path to located.located)
    assertEquals(ProgramFound.Missing, findProgram("codex", env, null))
    assertEquals(ProgramFound.Missing, findProgram("an-agent-of-the-user", env, null))
  }

  @Test
  fun `a located program that is gone is LocatedGone, also when one stands on PATH`(@TempDir dir: Path) {
    fakeCli(dir.resolve("a"), "claude", "2.1.352")
    val gone = dir.resolve("own/claude").toString()
    assertEquals(ProgramFound.LocatedGone(gone), findProgram("claude", path(dir.resolve("a")), gone))
  }

  @Test
  fun `a folder, a file that cannot be started and a link in a circle are no program`(@TempDir dir: Path) {
    Files.createDirectories(dir.resolve("a/claude"))
    Files.createDirectories(dir.resolve("b"))
    Files.writeString(dir.resolve("b/claude"), "#!/bin/sh\n")
    Files.createDirectories(dir.resolve("c"))
    Files.createSymbolicLink(dir.resolve("c/claude"), dir.resolve("c/other"))
    Files.createSymbolicLink(dir.resolve("c/other"), dir.resolve("c/claude"))
    for (folder in listOf("a", "b", "c")) {
      val at = dir.resolve(folder).resolve("claude").toString()
      assertEquals(ProgramFound.Missing, findProgram("claude", path(dir.resolve(folder)), null), folder)
      assertEquals(ProgramFound.LocatedGone(at), findProgram("claude", path(), at), folder)
    }
    val good = fakeCli(dir.resolve("d"), "claude", "2.1.352")
    assertEquals(good.toString(), there(findProgram("claude", path(dir.resolve("a"), dir.resolve("b"), dir.resolve("c"), dir.resolve("d")), null)).path)
  }

  @Test
  fun `a link to a native program is followed to its end`(@TempDir dir: Path) {
    val kinds = listOf(intArrayOf(0xCF, 0xFA, 0xED, 0xFE), intArrayOf(0xCA, 0xFE, 0xBA, 0xBE), intArrayOf(0x7F, 0x45, 0x4C, 0x46))
    for ((k, magic) in kinds.withIndex()) {
      val real = native(dir.resolve("versions$k/2.1.352"), *magic)
      val middle = Files.createSymbolicLink(dir.resolve("middle$k"), real)
      Files.createDirectories(dir.resolve("bin$k"))
      val link = Files.createSymbolicLink(dir.resolve("bin$k/claude"), middle)
      val found = there(findProgram("claude", path(dir.resolve("bin$k")), null))
      assertEquals(link.toString(), found.path)
      assertEquals(real.toRealPath().toString(), found.start)
      assertEquals(real.toRealPath().toString(), found.mark.realPath)
      assertFalse(found.script)
    }
  }

  @Test
  fun `a script stays as it was found, and is a script`(@TempDir dir: Path) {
    val script = dir.resolve("lib/codex.js")
    Files.createDirectories(script.parent)
    Files.writeString(script, "#!/usr/bin/env node\n")
    Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwx------"))
    Files.createDirectories(dir.resolve("bin"))
    val link = Files.createSymbolicLink(dir.resolve("bin/codex"), script)
    val found = there(findProgram("codex", path(dir.resolve("bin")), null))
    assertEquals(link.toString(), found.start)
    assertTrue(found.script)
    assertEquals(script.toRealPath().toString(), found.mark.realPath)
  }

  @Test
  fun `a program that starts others by the name of its link stays as it was found`(@TempDir dir: Path) {
    for (name in listOf("mise", "volta-shim")) {
      val real = native(dir.resolve("$name-home/$name"), 0xCF, 0xFA, 0xED, 0xFE)
      Files.createDirectories(dir.resolve("$name-shims"))
      val link = Files.createSymbolicLink(dir.resolve("$name-shims/codex"), real)
      val found = there(findProgram("codex", path(dir.resolve("$name-shims")), null))
      assertEquals(link.toString() to true, found.start to found.script, name)
    }
  }

  @Test
  fun `a path with spaces and a name with quotes go through`(@TempDir dir: Path) {
    val file = fakeCli(dir.resolve("my programs"), "cla'ude \"x\"", "2.1.352")
    val found = there(findProgram("claude", path(), file.toString()))
    assertEquals(file.toString(), found.start)
    val env = programEnv(found, path(dir.resolve("a")))
    assertEquals(file.toString(), env["CLAUDE_CODE_EXECUTABLE"])
    assertEquals("${dir.resolve("my programs")}:${dir.resolve("a")}", env["PATH"])
  }

  @Test
  fun `Claude Code gets CLAUDE_CODE_EXECUTABLE, Codex CODEX_PATH, no other agent gets either`(@TempDir dir: Path) {
    fun given(agentId: String, name: String): Map<String, String> {
      fakeCli(dir, name, "1.0.0")
      return programEnv(there(findProgram(agentId, path(dir), null)), path(dir)) - "PATH" - "HOME"
    }
    assertEquals(mapOf("CLAUDE_CODE_EXECUTABLE" to "$dir/claude"), given("claude", "claude"))
    assertEquals(mapOf("CODEX_PATH" to "$dir/codex"), given("codex", "codex"))
    assertEquals(emptyMap<String, String>(), given("gemini", "gemini"))
    assertEquals(emptyMap<String, String>(), given("antigravity", "agy"))
  }

  @Test
  fun `a variable that the user's shell sets is replaced`(@TempDir dir: Path) {
    fakeCli(dir, "codex", "0.180.0")
    val env = path(dir) + mapOf("CODEX_PATH" to "/another/codex", "LANG" to "C")
    val given = programEnv(there(findProgram("codex", env, null)), env)
    assertEquals("$dir/codex", given["CODEX_PATH"])
    assertEquals("C", given["LANG"])
  }
}
