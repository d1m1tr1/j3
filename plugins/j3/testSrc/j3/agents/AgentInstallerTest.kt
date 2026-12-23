package j3.agents

import j3.withTempHome
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.exists

class AgentInstallerTest {
  private fun zip(vararg entries: Pair<String, String>): ByteArray {
    val bytes = ByteArrayOutputStream()
    ZipOutputStream(bytes).use { out -> for ((name, content) in entries) { out.putNextEntry(ZipEntry(name)); out.write(content.toByteArray()); out.closeEntry() } }
    return bytes.toByteArray()
  }

  private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

  private fun pkg(archive: ByteArray, sha: String = sha256(archive)) =
    AgentPackage("claude-acp", "Claude agent", "0.112.0", "https://example.invalid/agent.zip", sha, "./claude-agent-acp")

  private class Downloads(private val archive: ByteArray) : (String, Path) -> Unit {
    var count = 0
    override fun invoke(url: String, target: Path) {
      count++
      Files.write(target, archive)
    }
  }

  @Test
  fun `install verifies, unpacks and marks the command executable`() = withTempHome { home ->
    val archive = zip("claude-agent-acp" to "#!/bin/sh\necho hi\n", "lib/data.txt" to "x")
    val installer = AgentInstaller(download = Downloads(archive))
    assertNull(installer.installed(pkg(archive)))
    val command = installer.install(pkg(archive))
    assertEquals(home.resolve("agents/claude-acp/0.112.0/claude-agent-acp"), command)
    assertTrue(Files.isExecutable(command))
    assertTrue(home.resolve("agents/claude-acp/0.112.0/lib/data.txt").exists())
    assertEquals(command, installer.installed(pkg(archive)))
  }

  @Test
  fun `an earlier version on the disk does not stand in for the pinned one, and stays for the threads that run it`() = withTempHome { home ->
    val archive = zip("claude-agent-acp" to "x")
    val old = AgentInstaller(download = Downloads(archive)).install(pkg(archive))
    val pinned = pkg(archive).copy(version = "0.119.2")
    val downloads = Downloads(archive)
    val installer = AgentInstaller(download = downloads)
    assertNull(installer.installed(pinned))
    assertEquals(home.resolve("agents/claude-acp/0.119.2/claude-agent-acp"), installer.install(pinned))
    assertEquals(1, downloads.count)
    assertTrue(Files.isExecutable(old))
  }

  @Test
  fun `files that are executable in the archive stay executable`() = withTempHome { home ->
    val zipFile = Files.createTempFile("agent", ".zip").also { Files.delete(it) }
    java.nio.file.FileSystems.newFileSystem(zipFile, mapOf("create" to "true", "enablePosixFileAttributes" to "true")).use { fs ->
      Files.writeString(fs.getPath("claude-agent-acp"), "x")
      Files.writeString(fs.getPath("helper"), "y")
      Files.writeString(fs.getPath("notes.txt"), "z")
      Files.setPosixFilePermissions(fs.getPath("helper"), java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"))
      Files.setPosixFilePermissions(fs.getPath("notes.txt"), java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"))
    }
    val archive = Files.readAllBytes(zipFile)
    Files.delete(zipFile)
    AgentInstaller(download = Downloads(archive)).install(pkg(archive))
    assertTrue(Files.isExecutable(home.resolve("agents/claude-acp/0.112.0/helper")))
    assertFalse(Files.isExecutable(home.resolve("agents/claude-acp/0.112.0/notes.txt")))
  }

  @Test
  fun `two installs at the same time download once`() = withTempHome { home ->
    val archive = zip("claude-agent-acp" to "x")
    val downloads = java.util.concurrent.atomic.AtomicInteger()
    val slow: (String, Path) -> Unit = { _, target -> downloads.incrementAndGet(); Thread.sleep(300); Files.write(target, archive) }
    val results = java.util.concurrent.CopyOnWriteArrayList<Any>()
    val threads = List(2) { Thread { results += runCatching { AgentInstaller(download = slow).install(pkg(archive)) }.getOrElse { it } } }
    threads.forEach { it.start() }
    threads.forEach { it.join() }
    assertEquals(1, downloads.get())
    val expected = home.resolve("agents/claude-acp/0.112.0/claude-agent-acp")
    assertEquals(listOf<Any>(expected, expected), results.toList())
  }

  @Test
  fun `a checksum mismatch is refused and leaves nothing behind`() = withTempHome { home ->
    val archive = zip("claude-agent-acp" to "x")
    val installer = AgentInstaller(download = Downloads(archive))
    val error = assertThrows(AgentInstallException::class.java) { installer.install(pkg(archive, sha = "00".repeat(32))) }
    assertEquals("Download of Claude agent 0.112.0 failed its integrity check. Nothing was installed.", error.message)
    assertFalse(home.resolve("agents/claude-acp").exists())
  }

  @Test
  fun `an already installed version is not downloaded again`() = withTempHome {
    val archive = zip("claude-agent-acp" to "x")
    val downloads = Downloads(archive)
    val installer = AgentInstaller(download = downloads)
    installer.install(pkg(archive))
    installer.install(pkg(archive))
    assertEquals(1, downloads.count)
  }

  @Test
  fun `a download error is reported in plain words`() = withTempHome { home ->
    val installer = AgentInstaller(download = { _, _ -> throw IOException("timeout") })
    val error = assertThrows(AgentInstallException::class.java) { installer.install(pkg(zip("claude-agent-acp" to "x"))) }
    assertEquals("Could not download the Claude agent: timeout", error.message)
    assertFalse(home.resolve("agents/claude-acp").exists())
  }

  @Test
  fun `a zip entry that escapes the install folder is refused`() = withTempHome { home ->
    val archive = zip("../evil" to "x", "claude-agent-acp" to "x")
    val error = assertThrows(AgentInstallException::class.java) { AgentInstaller(download = Downloads(archive)).install(pkg(archive)) }
    assertEquals("The Claude agent archive is not safe to unpack. Nothing was installed.", error.message)
    assertFalse(home.resolve("agents/evil").exists())
    assertFalse(home.resolve("agents/claude-acp").exists())
  }

  @Test
  fun `an archive without the command is refused`() = withTempHome { home ->
    val archive = zip("readme.txt" to "x")
    val error = assertThrows(AgentInstallException::class.java) { AgentInstaller(download = Downloads(archive)).install(pkg(archive)) }
    assertEquals("The Claude agent archive does not contain claude-agent-acp. Nothing was installed.", error.message)
    assertFalse(home.resolve("agents/claude-acp").exists())
  }

  @Test
  fun `a wait for a shared install ends at once, the install goes on, and a failure says what failed`() = agentTest {
    val release = java.util.concurrent.CountDownLatch(1)
    val runs = java.util.concurrent.atomic.AtomicInteger()
    val shared = SharedInstall({ null }, {
      runs.incrementAndGet()
      release.await()
      Path.of("/x/agent")
    })
    val first = async { shared.command {} }
    val second = async { shared.command {} }
    kotlinx.coroutines.withTimeout(10_000) { while (runs.get() == 0) kotlinx.coroutines.delay(10) }
    // Given up on while the install runs: the wait ends at once, the install does not.
    kotlinx.coroutines.withTimeout(1_000) { first.cancelAndJoin() }
    release.countDown()
    assertEquals(Path.of("/x/agent"), kotlinx.coroutines.withTimeout(10_000) { second.await() })
    assertEquals(1, runs.get())
    val failing = SharedInstall({ null }, { throw AgentInstallException("Could not download the Claude agent: timeout") })
    val failure = runCatching { kotlinx.coroutines.withTimeout(10_000) { failing.command {} } }.exceptionOrNull()
    assertEquals("Could not download the Claude agent: timeout", failure?.message)
  }
}
