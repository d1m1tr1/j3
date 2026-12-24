// j3: signing of the macOS image, see build/src/org/jetbrains/intellij/build/J3MacSigning.kt.
package org.jetbrains.intellij.build

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path

class J3MacSigningTest {
  private val identity = "Developer ID Application: Someone (ABCDE12345)"
  private val env = mapOf(J3_SIGN_IDENTITY_ENV to identity, J3_SIGN_KEYCHAIN_ENV to "/tmp/k.keychain-db")

  @Test
  fun `retry only a failed timestamp and keep the identity private`(@TempDir root: Path) {
    val target = machO(root.resolve("sample"), 2)
    val plist = Files.createFile(root.resolve("sample.plist"))
    val unavailable = "The timestamp service is not available."
    fun checkAttempts(errors: List<String>, expected: List<Long>, timestamp: Boolean = true, archive: Boolean = false) {
      val delays = ArrayList<Long>()
      val commands = ArrayList<List<String>>()
      val signer = J3MacSignTool(J3MacSigning(identity, "k", timestamp), plist, { delays.add(it) }) { command ->
        commands.add(command)
        if (commands.size <= errors.size) error("$identity: ${errors[commands.size - 1]}")
        ""
      }
      val type = if (archive) "application/x-mac-app-zip" else "application/x-mac-app-bin"
      val result = runCatching { signer.sign(listOf(target), null, mapOf("mac_codesign_identity" to "x", "contentType" to type)) }
      assertEquals(expected, delays)
      assertEquals(expected.size + 1, commands.size)
      assertEquals(1, commands.distinct().size)
      assertEquals(errors.size < commands.size, result.isSuccess)
      assertFalse(result.exceptionOrNull()?.stackTraceToString().orEmpty().contains(identity))
    }
    checkAttempts(listOf(unavailable, unavailable), listOf(5_000L, 15_000L))
    checkAttempts(List(6) { unavailable }, listOf(5_000L, 15_000L, 30_000L, 60_000L, 120_000L))
    checkAttempts(listOf(unavailable, "invalid certificate"), listOf(5_000L))
    checkAttempts(listOf("invalid certificate"), emptyList())
    checkAttempts(listOf(unavailable), emptyList(), timestamp = false)
    checkAttempts(listOf(unavailable), emptyList(), archive = true)
  }

  @Test
  fun `without both variables the build has the platform's own tools, as before`(@TempDir root: Path) {
    for (unset in listOf(emptyMap(), mapOf(J3_SIGN_IDENTITY_ENV to identity), mapOf(J3_SIGN_KEYCHAIN_ENV to "/k"), mapOf(J3_SIGN_IDENTITY_ENV to " ", J3_SIGN_KEYCHAIN_ENV to "/k"))) {
      assertNull(j3MacSigning(unset), "$unset")
      assertSame(ProprietaryBuildTools.DUMMY, j3ProprietaryBuildTools(unset, root) { error("nothing runs") })
      assertFalse(j3SignsMac(unset))
    }
    assertTrue(j3SignsMac(env))
    assertFalse(j3MacSigning(env).toString().contains("Someone"), "the identity is never in a log")
  }

  private fun tool(root: Path, ran: MutableList<List<String>>, run: (List<String>) -> String = { ran += it; "" }): J3MacSignTool {
    Files.createDirectories(root.resolve("build/mac"))
    Files.writeString(root.resolve(J3_ENTITLEMENTS), "<plist/>")
    return j3ProprietaryBuildTools(env, root, run).signTool as J3MacSignTool
  }

  private fun machO(file: Path, fileType: Int): Path {
    val header = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN).putInt(0xFEEDFACF.toInt()).putInt(0x0100000C).putInt(0).putInt(fileType)
    return Files.write(file, header.array())
  }

  @Test
  fun `a binary is signed with the runtime, a timestamp and the keychain, and an executable with j3's entitlements`(@TempDir root: Path) {
    val ran = ArrayList<List<String>>()
    val tool = tool(root, ran)
    assertEquals(SignNativeFileMode.ENABLED, tool.signNativeFileMode)
    assertFalse(tool.macOsCodesignIdentity.certificateID.contains("Someone"))
    val exe = machO(root.resolve("j3"), 2)
    val lib = machO(root.resolve("libx.dylib"), 6)
    tool.sign(listOf(exe, lib), null, mapOf("mac_codesign_identity" to "ignored", "contentType" to "application/x-mac-app-bin"))
    val entitlements = root.resolve(J3_ENTITLEMENTS).toString()
    assertEquals(
      listOf(
        listOf("/usr/bin/codesign", "--force", "--timestamp", "--options", "runtime", "--keychain", "/tmp/k.keychain-db", "--sign", identity, "--entitlements", entitlements, exe.toString()),
        listOf("/usr/bin/codesign", "--force", "--timestamp", "--options", "runtime", "--keychain", "/tmp/k.keychain-db", "--sign", identity, lib.toString()),
      ),
      ran,
    )
    assertTrue(isMachOExecutable(exe))
    assertFalse(isMachOExecutable(lib))
  }

  @Test
  fun `Windows and Linux files are left alone, and a failure never names the identity`(@TempDir root: Path) {
    val ran = ArrayList<List<String>>()
    tool(root, ran).sign(listOf(root.resolve("j3.exe")), null, mapOf("contentType" to "application/x-exe"))
    assertEquals(emptyList<List<String>>(), ran)
    val failing = tool(root, ran) { command -> error("codesign failed for ${command.last()}: $identity: no identity found") }
    val lib = machO(root.resolve("liby.dylib"), 6)
    val message = runCatching { failing.sign(listOf(lib), null, mapOf("mac_codesign_identity" to "x")) }.exceptionOrNull()!!.message!!
    assertFalse(message.contains("Someone"), message)
    assertTrue(message.contains("<identity>"), message)
  }

  @Test
  fun `the app in its archive is signed inside out - the runtime and helpers first, the app last - and packed again`(@TempDir root: Path) {
    val ran = ArrayList<List<String>>()
    val tool = tool(root, ran) { command ->
      ran += command
      // ditto -x: the archive's app, with the Java runtime bundle and a helper app in it.
      if (command[1] == "-x") {
        val app = Path.of(command.last()).resolve("j3.app")
        Files.createDirectories(app.resolve("Contents/jbr/Contents/Home/bin"))
        Files.writeString(app.resolve("Contents/jbr/Contents/Info.plist"), "<plist/>")
        Files.createDirectories(app.resolve("Contents/Helpers/Helper.app/Contents"))
        Files.writeString(app.resolve("Contents/Info.plist"), "<plist/>")
      }
      ""
    }
    val sit = Files.writeString(root.resolve("j3-aarch64.sit"), "zip")
    tool.sign(listOf(sit), null, mapOf("mac_codesign_identity" to "x", "contentType" to "application/x-mac-app-zip"))
    val signed = ran.filter { it.first() == "/usr/bin/codesign" }.map { it.last().substringAfter("j3.app").ifEmpty { "j3.app" } to ("--entitlements" in it) }
    assertEquals(listOf("/Contents/Helpers/Helper.app" to true, "/Contents/jbr" to false, "j3.app" to true), signed)
    assertEquals(listOf("/usr/bin/ditto", "-c", "-k", "--norsrc", "--noextattr", "--noqtn", "--keepParent"), ran.last().take(7))
    assertEquals(sit.toString(), ran.last().last())
  }

  @Test
  fun `a local trial with a self-signed certificate asks no timestamp`(@TempDir root: Path) {
    val trial = j3MacSigning(env + (J3_SIGN_NO_TIMESTAMP_ENV to "1"))!!
    val tool = J3MacSignTool(trial, root.resolve("e.plist")) { "" }
    assertFalse("--timestamp" in tool.codesign(root.resolve("x"), entitled = false))
  }
}
