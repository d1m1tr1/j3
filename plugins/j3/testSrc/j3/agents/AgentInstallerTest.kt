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

  private class Downloads(private val archive: ByteArray) : (String, Path, (Long) -> Unit) -> Unit {
    var count = 0
    override fun invoke(url: String, target: Path, read: (Long) -> Unit) {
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
  fun `a folder that is held for a moment is moved when it is free`() = withTempHome { home ->
    val made = Files.createDirectories(home.resolve("made"))
    Files.writeString(made.resolve("a"), "x")
    var tries = 0
    val held: (Path, Path) -> Unit = { from, to -> if (++tries < 4) throw java.nio.file.AccessDeniedException("$from") else Files.move(from, to) }
    moveWhole(made, home.resolve("there"), waitMs = 10_000, move = held)
    assertEquals(4, tries)
    assertEquals("x", Files.readString(home.resolve("there/a")))
  }

  @Test
  fun `a folder that stays held, is not there, or lies where nothing is waited for fails with its own error`() = withTempHome { home ->
    var tries = 0
    val held: (Path, Path) -> Unit = { from, _ -> tries++; throw java.nio.file.AccessDeniedException("$from") }
    assertThrows(java.nio.file.AccessDeniedException::class.java) { moveWhole(home.resolve("a"), home.resolve("b"), waitMs = 300, move = held) }
    assertTrue(tries > 1)
    tries = 0
    assertThrows(java.nio.file.AccessDeniedException::class.java) { moveWhole(home.resolve("a"), home.resolve("b"), waitMs = 0, move = held) }
    assertEquals(1, tries)
    val began = System.nanoTime()
    assertThrows(java.nio.file.NoSuchFileException::class.java) { moveWhole(home.resolve("a"), home.resolve("b"), waitMs = 10_000) }
    assertTrue(System.nanoTime() - began < 5_000_000_000)
  }

  @Test
  fun `the end of j3 ends the wait for a held folder, and the version that was there is back`() = withTempHome { home ->
    val target = Files.createDirectories(home.resolve("1.0.0"))
    Files.writeString(target.resolve("a"), "old")
    val made = Files.createDirectories(home.resolve("made"))
    val move: (Path, Path) -> Unit = { from, to ->
      if (from == made) { Thread.currentThread().interrupt(); throw java.nio.file.AccessDeniedException("$from") }
      Files.move(from, to)
    }
    assertThrows(InstallStopped::class.java) { replaceFolder(made, target) { from, to -> moveWhole(from, to, waitMs = 10_000, move = move) } }
    Thread.interrupted()
    assertEquals("old", Files.readString(target.resolve("a")))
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
    val slow: (String, Path, (Long) -> Unit) -> Unit = { _, target, _ -> downloads.incrementAndGet(); Thread.sleep(300); Files.write(target, archive) }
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
    val installer = AgentInstaller(download = { _, _, _ -> throw IOException("timeout") })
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
    val shared = SharedInstall<Path>({ null }, { _, _ ->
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
    val failing = SharedInstall<Path>({ null }, { _, _ -> throw AgentInstallException("Could not download the Claude agent: timeout") })
    val failure = runCatching { kotlinx.coroutines.withTimeout(10_000) { failing.command {} } }.exceptionOrNull()
    assertEquals("Could not download the Claude agent: timeout", failure?.message)
  }

  /** A server of this test: [answer] gets each request with its whole address as it was asked. */
  private fun <T> serving(answer: (com.sun.net.httpserver.HttpExchange) -> Unit, use: (String) -> T): T {
    val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
    server.executor = java.util.concurrent.Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
    server.createContext("/") { it.use(answer) }
    server.start()
    return try { use("http://127.0.0.1:${server.address.port}") } finally { server.stop(0) }
  }

  @Test
  fun `N111 - a download says how many bytes there are so far`() = withTempHome { home ->
    val archive = zip("claude-agent-acp" to java.util.Random(7).let { r -> String(CharArray(1_500_000) { ('!'.code + r.nextInt(90)).toChar() }) })
    val said = ArrayList<Long>()
    serving({ it.sendResponseHeaders(200, archive.size.toLong()); it.responseBody.write(archive) }) { base ->
      AgentInstaller().install(pkg(archive).copy(archiveUrl = "$base/agent.zip"), said::add)
    }
    assertTrue(home.resolve("agents/claude-acp/0.112.0/claude-agent-acp").exists())
    assertEquals(archive.size.toLong(), said.last())
    assertTrue(said.size > 2 && said == said.sorted(), "$said")
  }

  @Test
  fun `N111 - an answer that is no archive is a failure with its number, whatever came with it`() = withTempHome {
    serving({ it.sendResponseHeaders(503, 3); it.responseBody.write("no!".toByteArray()) }) { base ->
      val error = assertThrows(AgentInstallException::class.java) { AgentInstaller().install(pkg(ByteArray(0)).copy(archiveUrl = "$base/agent.zip")) }
      assertEquals("Could not download the Claude agent: the server answered 503", error.message)
    }
  }

  @Test
  fun `N111 - the end of j3 ends the download at once, leaves nothing half, and starts none after it`() = withTempHome { home ->
    val began = java.util.concurrent.CountDownLatch(1)
    val release = java.util.concurrent.CountDownLatch(1)
    try {
      serving({ it.sendResponseHeaders(200, 1_000_000); it.responseBody.write(ByteArray(1000)); it.responseBody.flush(); began.countDown(); release.await() }) { base ->
        val pkg = pkg(ByteArray(0)).copy(archiveUrl = "$base/agent.zip")
        val runs = java.util.concurrent.atomic.AtomicInteger()
        val shared = SharedInstall({ null }, { _, _ -> runs.incrementAndGet(); AgentInstaller().install(pkg) })
        agentTest {
          val waits = async { runCatching { shared.command {} } }
          kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { began.await() }
          val from = System.nanoTime()
          kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { shared.stop(5_000) }
          assertTrue(System.nanoTime() - from < 4_000_000_000, "the server never ended its answer")
          assertTrue(kotlinx.coroutines.withTimeout(5_000) { waits.await() }.isFailure)
          assertFalse(home.resolve("agents/claude-acp").exists())
          assertTrue(runCatching { shared.command {} }.isFailure)
          assertEquals(1, runs.get())
        }
        release.countDown()
      }
    }
    finally {
      release.countDown()
    }
  }

  @Test
  fun `N111 - a shared install says its state, and each that waits hears the words, also one that came later`() = agentTest {
    val steps = java.util.concurrent.SynchronousQueue<Int>()
    var fail = false
    val shared = SharedInstall<Path>({ null }, { _, report ->
      report.say("Getting it")
      report.read(5, 10)
      steps.put(1)
      steps.take()
      if (fail) throw AgentInstallException("no network")
      Path.of("/x")
    })
    assertEquals(InstallState.Idle, shared.state.value)
    val heard = java.util.concurrent.CopyOnWriteArrayList<String>()
    val first = async { shared.command { heard += "first: $it" } }
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { steps.take() }
    assertEquals(InstallState.Running(5, 10), shared.state.value)
    val second = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { shared.command { heard += "second: $it" } }
    assertEquals(listOf("first: Getting it", "second: Getting it"), heard.toList())
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { steps.put(2) }
    assertEquals(first.await(), second.await())
    assertEquals(InstallState.Done, shared.state.value)
    fail = true
    val third = async { runCatching { shared.command {} } }
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { steps.take(); steps.put(2) }
    assertTrue(third.await().isFailure)
    assertEquals(InstallState.Failed("no network"), shared.state.value)
  }

  @Test
  fun `N111 - what an abrupt end left goes at the next start, and nothing else`(@org.junit.jupiter.api.io.TempDir root: Path, @org.junit.jupiter.api.io.TempDir other: Path) {
    fun folder(name: String) = Files.createDirectories(root.resolve(name))
    Files.writeString(folder("claude-acp/installing-1234567890").resolve("archive"), "half")
    folder("codex-acp/installing-42/lib")
    folder("claude-acp/removing-0.112.0-0000001234567890123")
    for (name in listOf("claude-acp/0.119.2", "claude-acp/installing-mine", "claude-acp/notes", "other/installing-7")) folder(name)
    Files.writeString(other.resolve("mine.txt"), "x")
    Files.createSymbolicLink(root.resolve("claude-acp/installing-99"), other)
    removeHalfInstalls(root)
    val left = Files.walk(root).use { all -> all.filter { it.nameCount == root.nameCount + 2 }.map { root.relativize(it).toString() }.toList().toSet() }
    assertEquals(setOf("claude-acp/0.119.2", "claude-acp/installing-mine", "claude-acp/notes", "claude-acp/installing-99", "other/installing-7"), left)
    assertTrue(other.resolve("mine.txt").exists())
    removeHalfInstalls(root.resolve("not-there"))
  }

  @Test
  fun `N111 - the old folder of the same version stays until the new one is whole, and is out of the way then`() = withTempHome { home ->
    val old = zip("claude-agent-acp" to "old")
    AgentInstaller(download = Downloads(old)).install(pkg(old))
    val command = home.resolve("agents/claude-acp/0.112.0/claude-agent-acp")
    val new = zip("claude-agent-acp" to "new")
    assertThrows(AgentInstallException::class.java) { AgentInstaller(download = { _, _, _ -> throw IOException("timeout") }).install(pkg(new)) }
    assertEquals("old", Files.readString(command))
    AgentInstaller(download = Downloads(new)).install(pkg(new))
    assertEquals("new", Files.readString(command))
    assertEquals(listOf("0.112.0"), Files.list(home.resolve("agents/claude-acp")).use { all -> all.map { it.fileName.toString() }.toList() })
  }

  @Test
  fun `N111 - the proxy of the settings counts first, then the one of the environment, and its exceptions`() {
    val direct = object : java.net.ProxySelector() {
      override fun select(uri: java.net.URI) = listOf(java.net.Proxy.NO_PROXY)
      override fun connectFailed(uri: java.net.URI, at: java.net.SocketAddress, e: IOException) = Unit
    }
    fun chosen(env: Map<String, String>, url: String = "https://github.com/a", settings: java.net.ProxySelector = direct) =
      (withEnvironmentProxy(settings, env).select(java.net.URI(url)).first().address() as? java.net.InetSocketAddress)?.let { "${it.hostString}:${it.port}" }
    assertNull(chosen(emptyMap()))
    assertEquals("proxy.local:3128", chosen(mapOf("HTTPS_PROXY" to "http://proxy.local:3128")))
    assertEquals("proxy.local:3128", chosen(mapOf("https_proxy" to "http://me:secret@proxy.local:3128/")))
    assertEquals("proxy.local:80", chosen(mapOf("ALL_PROXY" to "proxy.local")))
    assertNull(chosen(mapOf("HTTP_PROXY" to "http://proxy.local:3128")), "of http addresses only")
    assertEquals("proxy.local:3128", chosen(mapOf("http_proxy" to "http://proxy.local:3128"), "http://example.org/"))
    assertNull(chosen(mapOf("ALL_PROXY" to "socks5://proxy.local:1080")), "the JDK's client speaks to none")
    assertNull(chosen(mapOf("HTTPS_PROXY" to "::no address::")))
    for (none in listOf("*", "github.com", ".github.com, example.org", "example.org,github.com:443")) assertNull(chosen(mapOf("HTTPS_PROXY" to "http://p:1", "NO_PROXY" to none)), none)
    assertNull(chosen(mapOf("HTTPS_PROXY" to "http://p:1", "no_proxy" to "github.com"), "https://objects.github.com/a"))
    assertEquals("p:1", chosen(mapOf("HTTPS_PROXY" to "http://p:1", "NO_PROXY" to "hub.com"), "https://github.com/a"))
    assertEquals("set:9", chosen(mapOf("HTTPS_PROXY" to "http://p:1"), settings = java.net.ProxySelector.of(java.net.InetSocketAddress.createUnresolved("set", 9))))
  }

  private fun entry(name: String, content: String = "", mode: String = "0000644", type: Char = '0', link: String = "", prefix: String = "", size: Int = content.toByteArray().size) =
    tarEntry(name, content, mode, type, link, prefix, size)
  private fun tarGz(vararg entries: ByteArray, end: ByteArray = ByteArray(1024)) = tarGzOf(*entries, end = end)

  private fun tarPkg(archive: ByteArray) = pkg(archive).copy(archiveUrl = "https://example.invalid/agent.tar.gz", leftOut = setOf("claude"))

  @Test
  fun `the sum is of the whole archive, and the left-out file is not unpacked`() = withTempHome { home ->
    val archive = zip("claude-agent-acp" to "x", "claude" to "the copy", "lib/claude" to "another file")
    val pkg = pkg(archive).copy(leftOut = setOf("claude"))
    AgentInstaller(download = Downloads(archive)).install(pkg)
    val folder = home.resolve("agents/claude-acp/0.112.0")
    assertFalse(folder.resolve("claude").exists())
    assertEquals("another file", Files.readString(folder.resolve("lib/claude")))
    // An archive without the file is as good.
    val without = zip("claude-agent-acp" to "x")
    assertTrue(AgentInstaller(download = Downloads(without)).install(pkg(without).copy(version = "0.113.0", leftOut = setOf("claude"))).exists())
    // The sum covers what is not unpacked.
    val changed = zip("claude-agent-acp" to "x", "claude" to "another copy")
    assertThrows(AgentInstallException::class.java) { AgentInstaller(download = Downloads(changed)).install(pkg.copy(version = "0.114.0")) }
    assertFalse(home.resolve("agents/claude-acp/0.114.0").exists())
  }

  @Test
  fun `N97 - a tar archive is unpacked with its folders and the right to run, and without the left-out file`() = withTempHome { home ->
    val large = "0123456789".repeat(400)
    val archive = tarGz(
      entry("./", type = '5', mode = "0000755"), entry("./claude-agent-acp", large, mode = "0000755"), entry("claude", "the copy", mode = "0000755"),
      entry("lib/", type = '5', mode = "0000755"), entry("lib/claude", "another file"), entry("notes.txt", "", prefix = "deep/er"),
    )
    AgentInstaller(download = Downloads(archive)).install(tarPkg(archive))
    val folder = home.resolve("agents/claude-acp/0.112.0")
    assertEquals(large, Files.readString(folder.resolve("claude-agent-acp")))
    assertTrue(Files.isExecutable(folder.resolve("claude-agent-acp")))
    assertFalse(folder.resolve("claude").exists())
    assertEquals("another file", Files.readString(folder.resolve("lib/claude")))
    assertFalse(Files.isExecutable(folder.resolve("lib/claude")))
    assertTrue(folder.resolve("deep/er/notes.txt").exists())
  }

  @Test
  fun `N97 - a tar archive with a link, or a name that leads out, is refused whole`() = withTempHome { home ->
    val good = entry("claude-agent-acp", "x", mode = "0000755")
    val outside = "/evil-j3-test"
    for ((what, bad) in listOf(
      "two dots" to entry("../evil", "x"), "two dots in the middle" to entry("lib/../../evil", "x"), "a whole path" to entry(outside, "x"),
      "two dots of a folder" to entry("../evil", type = '5'), "two dots of the first field" to entry("evil", "x", prefix = ".."),
      "a link" to entry("lib", type = '2', link = "/tmp"), "a hard link" to entry("lib", type = '1', link = "claude-agent-acp"),
      "a device" to entry("lib", type = '3'), "a longer name" to entry("././@LongLink", "x", type = 'L'), "the folder itself" to entry(".", "x"),
    )) {
      val archive = tarGz(good, bad)
      val error = assertThrows(AgentInstallException::class.java, { AgentInstaller(download = Downloads(archive)).install(tarPkg(archive)) }, what)
      assertEquals("The Claude agent archive is not safe to unpack. Nothing was installed.", error.message, what)
      assertFalse(home.resolve("agents/claude-acp").exists(), what)
      assertFalse(home.resolve("evil").exists() || home.resolve("agents/evil").exists(), what)
    }
  }

  @Test
  fun `N97 - a tar archive that ends too early or has a damaged header leaves nothing`() = withTempHome { home ->
    val damaged = entry("lib", "x").also { it[0] = 'L'.code.toByte() }
    for ((what, archive) in listOf(
      "in a file" to tarGz(entry("claude-agent-acp", "x", size = 5_000), end = ByteArray(0)), "a damaged header" to tarGz(entry("claude-agent-acp", "x"), damaged),
      "no tar" to "nothing of the kind".toByteArray(),
    )) {
      val error = assertThrows(AgentInstallException::class.java, { AgentInstaller(download = Downloads(archive)).install(tarPkg(archive)) }, what)
      assertEquals("Could not unpack the Claude agent. Nothing was installed.", error.message, what)
      assertFalse(home.resolve("agents/claude-acp").exists(), what)
    }
  }

  @Test
  fun `N97 - an adapter for another processor does not stand in for this one's`() = withTempHome { home ->
    val intel = zip("claude-agent-acp" to "x64")
    val arm = zip("claude-agent-acp" to "arm64")
    AgentInstaller(download = Downloads(intel)).install(pkg(intel))
    val installer = AgentInstaller(download = Downloads(arm))
    assertNull(installer.installed(pkg(arm)), "the j3 home came from another computer")
    assertEquals("arm64", Files.readString(installer.install(pkg(arm))))
    assertTrue(installer.installed(pkg(arm)) != null)
    // One that does not say which archive it came from can be for any computer.
    Files.delete(home.resolve("agents/claude-acp/0.112.0/.j3-archive"))
    assertNull(installer.installed(pkg(arm)))
  }
}
