package j3.talk

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.jar.JarFile
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/**
 * The bridge that j3 gives an agent on Windows ([windowsBridge]): a real process of the Java of this run, over a real
 * Unix socket. It runs on any system.
 */
@OptIn(ExperimentalPathApi::class)
class BridgeTest {
  // A socket's path is short, and its folder has a blank as a user's name can.
  private val home: Path = Files.createTempDirectory(if (j3.agents.ON_WINDOWS) Path.of(System.getProperty("java.io.tmpdir")) else Path.of("/tmp"), "j 3b")
  private val socket = home.resolve("s.sock")
  private val listening: ServerSocketChannel = ServerSocketChannel.open(StandardProtocolFamily.UNIX).bind(UnixDomainSocketAddress.of(socket))
  private val secret = "s".repeat(64)
  private val java: Path = Path.of(System.getProperty("java.home"), "bin", if (j3.agents.ON_WINDOWS) "java.exe" else "java")
  private var process: Process? = null

  @AfterEach
  fun after() {
    process?.destroyForcibly()?.waitFor(5, TimeUnit.SECONDS)
    listening.close()
    home.deleteRecursively()
  }

  private fun start(env: Map<String, String> = bridgeEnvironment(secret, windows = true)): Process =
    ProcessBuilder(windowsBridge(java, checkNotNull(bridgeJar()), socket))
      .also { it.environment().remove(TALK_SECRET_ENV); it.environment().putAll(env) }.start().also { process = it }

  private fun <T> soon(what: () -> T): T = CompletableFuture.supplyAsync(what).get(20, TimeUnit.SECONDS)

  @Test
  fun `the secret goes first, then the bytes go both ways as they are`() {
    val bridge = start()
    val client = soon { listening.accept() }
    val input = Channels.newInputStream(client)
    assertArrayEquals((secret + "\n").toByteArray(), soon { input.readNBytes(65) })
    // No text of one encoding: each byte there is, a line end of Windows, and more than any buffer holds.
    val bytes = ByteArray(300_000) { (it * 31 + it / 256).toByte() }
    CompletableFuture.runAsync { bridge.outputStream.write(bytes); bridge.outputStream.flush() }
    assertArrayEquals(bytes, soon { input.readNBytes(bytes.size) })
    CompletableFuture.runAsync { Channels.newOutputStream(client).write(bytes) }
    assertArrayEquals(bytes, soon { bridge.inputStream.readNBytes(bytes.size) })
    client.close()
  }

  @Test
  fun `a short line is passed on at once, while both sides stay open`() {
    val bridge = start()
    val client = soon { listening.accept() }
    val input = Channels.newInputStream(client)
    soon { input.readNBytes(65) }
    repeat(3) {
      bridge.outputStream.write("ask\n".toByteArray())
      bridge.outputStream.flush()
      assertEquals("ask\n", soon { input.readNBytes(4) }.decodeToString())
      Channels.newOutputStream(client).write("say\n".toByteArray())
      assertEquals("say\n", soon { bridge.inputStream.readNBytes(4) }.decodeToString())
    }
    client.close()
  }

  @Test
  fun `it ends when j3 closes the socket, while the agent still holds it open`() {
    val bridge = start()
    val client = soon { listening.accept() }
    soon { Channels.newInputStream(client).readNBytes(65) }
    client.close()
    assertTrue(bridge.waitFor(20, TimeUnit.SECONDS))
    assertEquals(0, bridge.exitValue())
  }

  @Test
  fun `when the agent closes its side j3 sees the end, and an answer on its way still arrives`() {
    val bridge = start()
    val client = soon { listening.accept() }
    val input = Channels.newInputStream(client)
    soon { input.readNBytes(65) }
    bridge.outputStream.close()
    assertEquals(-1, soon { input.read() })
    Channels.newOutputStream(client).write("late\n".toByteArray())
    client.close()
    assertEquals("late\n", soon { bridge.inputStream.readAllBytes() }.decodeToString())
    assertTrue(bridge.waitFor(20, TimeUnit.SECONDS))
  }

  @Test
  fun `with no secret nothing is asked of j3, and with no socket it ends`() {
    val none = start(env = emptyMap())
    assertTrue(none.waitFor(20, TimeUnit.SECONDS))
    assertNotEquals(0, none.exitValue())
    listening.configureBlocking(false)
    assertEquals(null, listening.accept(), "it connected without a secret")
    listening.close()
    Files.deleteIfExists(socket)
    val alone = start()
    val said = soon { alone.errorStream.readAllBytes() }.decodeToString()
    assertTrue(alone.waitFor(20, TimeUnit.SECONDS))
    assertNotEquals(0, alone.exitValue())
    assertFalse(secret in said, said)
  }

  @Test
  fun `the options of Java that the environment has are not taken`() {
    // A project can name variables for its agent: none of them may put code into the bridge.
    val bridge = ProcessBuilder(windowsBridge(java, checkNotNull(bridgeJar()), socket)).also {
      for (name in listOf("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS")) it.environment()[name] = "-javaagent:none.jar"
      it.environment().putAll(bridgeEnvironment(secret, windows = true))
    }.start().also { process = it }
    val client = soon { listening.accept() }
    assertEquals(secret, soon { Channels.newInputStream(client).readNBytes(64) }.decodeToString())
    client.close()
    assertTrue(bridge.waitFor(20, TimeUnit.SECONDS))
  }

  @Test
  fun `on Windows the bridge is j3's own Java with one small jar, by whole paths, and never the secret`(@TempDir dir: Path) {
    val argv = windowsBridge(Path.of("/j 3/jbr/bin/java.exe"), Path.of("/j 3/lib/j3-bridge.jar"), Path.of("/u/run/talk-a.sock"))
    assertEquals("/j 3/jbr/bin/java.exe", argv.first().replace('\\', '/'))
    assertEquals(listOf("-cp", "/j 3/lib/j3-bridge.jar", "j3.talk.Bridge", "/u/run/talk-a.sock"), argv.takeLast(4).map { it.replace('\\', '/') })
    assertTrue(argv.containsAll(listOf("-Xshare:auto", "-XX:TieredStopAtLevel=1", "-Xmx32m")), argv.toString())
    assertEquals(mapOf(TALK_SECRET_ENV to secret, "JAVA_TOOL_OPTIONS" to "", "_JAVA_OPTIONS" to "", "JDK_JAVA_OPTIONS" to "", "SystemRoot" to "C:\\Windows"),
                 bridgeEnvironment(secret, windows = true, root = "C:\\Windows"))
    assertEquals(mapOf(TALK_SECRET_ENV to secret), bridgeEnvironment(secret, windows = false, root = "C:\\Windows"))
    // `;` parts the entries of a class path: the rest of the name would be a folder of classes of its own.
    assertThrows<IOException> { windowsBridge(java, Path.of("/a;b/j3-bridge.jar"), socket) }
  }

  @Test
  fun `a bridge that is not there gives no command`(@TempDir dir: Path) {
    assertThrows<IOException> { bridgeCommand(home, "a", windows = true, java = dir.resolve("java.exe"), jar = bridgeJar()) }
    assertThrows<IOException> { bridgeCommand(home, "a", windows = true, java = java, jar = null) }
    assertEquals(windowsBridge(java, bridgeJar()!!, talkSocket(home, "a")), bridgeCommand(home, "a", windows = true, java = java, jar = bridgeJar()))
  }

  @Test
  fun `the jar of the bridge has the bridge, the guard and nothing of j3`() {
    val jar = checkNotNull(bridgeJar())
    JarFile(jar.toFile()).use { open ->
      assertEquals(listOf("j3/run/Guard", "j3/talk/Bridge"), open.stream().map { it.name }.filter { it.endsWith(".class") }.map { it.removeSuffix(".class").substringBefore('$') }.distinct().sorted().toList())
    }
    assertTrue(Files.size(jar) < 64 * 1024, "${Files.size(jar)} bytes")
  }
}
