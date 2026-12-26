package j3.ui.web

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

/** The rule that an administrator adds once so that Chromium's sandbox works on Ubuntu. */
class LinuxRuleTest {
  @Test
  fun `the rule names the program of this j3 and nothing else`() {
    val rule = linuxRule("/home/x/my apps/j3/bin/j3")!!
    assertTrue("profile j3-browser \"/home/x/my apps/j3/bin/j3\" flags=(unconfined) {\n  userns,\n}" in rule, rule)
    assertTrue(rule.startsWith(RULE_MARK), rule)
  }

  @Test
  fun `a path that would say more in a rule than its own name gets none`() {
    for (path in listOf("j3/bin/j3", "/home/*/j3", "/a\"b/j3", "/a\nb/j3", "/a{b,c}/j3", "/@{HOME}/j3", "/a\\b/j3", "/a[b]/j3", "/a?/j3", "/a^b/j3")) assertNull(linuxRule(path), path)
  }

  private fun run(root: Path, parser: String, rule: String = linuxRule("/opt/j3/bin/j3")!!): Int {
    val bin = Files.createDirectories(root.resolve("bin"))
    val program = bin.resolve("apparmor_parser")
    Files.writeString(program, "#!/bin/sh\n$parser\n")
    Files.setPosixFilePermissions(program, PosixFilePermissions.fromString("rwxr-xr-x"))
    val command = ruleCommand(rule, root.resolve("rules").toString(), program.toString())
    return ProcessBuilder(command).redirectErrorStream(true).start().run { inputStream.readAllBytes(); waitFor() }
  }

  @Test
  fun `the question of Linux begins with what it is for`() {
    val shown = ruleCommand("rule", "/etc/apparmor.d", "/usr/sbin/apparmor_parser").joinToString(" ")
    assertTrue(shown.startsWith("/bin/sh -c # Allows the browser of j3 (/etc/apparmor.d/j3)\n"), shown)
  }

  private fun files(root: Path) = Files.list(root.resolve("rules")).use { all -> all.map { it.fileName.toString() }.sorted().toList() }

  @Test
  @DisabledOnOs(OS.WINDOWS)
  fun `the rule is loaded first and kept then`(@TempDir root: Path) {
    Files.createDirectories(root.resolve("rules"))
    assertEquals(0, run(root, "[ \"\$1\" = -r ] && cp \"\$2\" '$root/loaded'"))
    assertEquals(listOf("j3"), files(root))
    assertEquals(linuxRule("/opt/j3/bin/j3"), Files.readString(root.resolve("rules/j3")))
    assertEquals(linuxRule("/opt/j3/bin/j3"), Files.readString(root.resolve("loaded")))
    assertEquals("rw-r--r--", PosixFilePermissions.toString(Files.getPosixFilePermissions(root.resolve("rules/j3"))))
    // j3 in another folder: its rule takes the place of the old one.
    assertEquals(0, run(root, "exit 0", linuxRule("/opt/new/bin/j3")!!))
    assertEquals(linuxRule("/opt/new/bin/j3"), Files.readString(root.resolve("rules/j3")))
  }

  @Test
  @DisabledOnOs(OS.WINDOWS)
  fun `a rule that Linux does not take leaves nothing behind`(@TempDir root: Path) {
    Files.createDirectories(root.resolve("rules"))
    assertTrue(run(root, "exit 1") != 0)
    assertEquals(emptyList<String>(), files(root))
  }

  @Test
  @DisabledOnOs(OS.WINDOWS)
  fun `a file of another is never replaced`(@TempDir root: Path) {
    val other = Files.createDirectories(root.resolve("rules")).resolve("j3")
    Files.writeString(other, "profile j3 /usr/bin/other {}\n")
    assertTrue(run(root, "touch '$root/loaded'") != 0)
    assertEquals("profile j3 /usr/bin/other {}\n", Files.readString(other))
    assertTrue(Files.notExists(root.resolve("loaded")))
    Files.delete(other)
    // Something that is no file is not read: a pipe would hold the question open for ever.
    Files.createDirectory(other)
    assertTrue(run(root, "touch '$root/loaded'") != 0)
    assertTrue(Files.isDirectory(other) && Files.notExists(root.resolve("loaded")))
    Files.delete(other)
    Files.createSymbolicLink(other, root.resolve("elsewhere"))
    assertTrue(run(root, "exit 0") != 0)
    assertTrue(Files.notExists(root.resolve("elsewhere")))
  }
}
