package j3.agents

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime

/** The adapter of Codex, which is a part of j3 (#111): one file that j3 lays into its own folder. */
class ShippedAdapterTest {
  @TempDir
  lateinit var dir: Path

  private val root get() = dir.resolve("agents")
  private val script get() = root.resolve("codex-acp/2.17.0/codex-acp.mjs")
  private val bin get() = dir.resolve("bin")
  private val env get() = mapOf("PATH" to "$bin")
  private var reads = 0
  private val source by lazy {
    ShippedAdapter("codex", "Codex", "codex-acp", "2.17.0", 20, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", { root }) { reads++; "abc".toByteArray() }
  }

  private fun node(version: String = "v26.8.2"): String {
    val file = Files.createDirectories(bin).resolve("node")
    Files.deleteIfExists(file)
    Files.writeString(file, "#!/bin/sh\necho $version\n").toFile().setExecutable(true)
    return "$file"
  }

  private fun failure(): Throwable? = runBlocking { runCatching { source.shared.command(env) {} }.exceptionOrNull() }

  @Test
  fun `it is laid into j3's folder once, and node runs it with no npm`() {
    val node = node()
    assertFalse(source.isWhole())
    assertEquals(listOf(node, "$script"), source.shared.ready(env))
    assertEquals("abc", Files.readString(script))
    Files.setLastModifiedTime(script, FileTime.fromMillis(1_000))
    assertEquals(listOf(node, "$script"), runBlocking { source.shared.command(env) { error("nothing is said: $it") } })
    assertEquals(1_000L to 1, Files.getLastModifiedTime(script).toMillis() to reads)
    assertTrue(source.isWhole())
    assertEquals(listOf("2.17.0"), Files.list(root.resolve("codex-acp")).use { all -> all.map { "${it.fileName}" }.toList() })
    assertEquals(InstallState.Idle, source.shared.state.value)
  }

  @Test
  fun `a file that is not j3's is replaced before it is run`() {
    node()
    for (other in listOf("abd", "", "abc and more")) {
      Files.createDirectories(script.parent)
      Files.writeString(script, other)
      assertFalse(source.isWhole(), other)
      source.shared.ready(env)
      assertEquals("abc", Files.readString(script), other)
    }
  }

  @Test
  fun `without a Node_js that is new enough nothing is written, and the start says what is missing`() {
    assertNull(source.shared.ready(env))
    assertEquals(versionWord("adapter.needsNode", "Codex", "20"), failure()?.message)
    node("v18.20.1")
    assertNull(source.shared.ready(env))
    assertEquals(versionWord("adapter.nodeTooOld", "Codex", "20", "18"), failure()?.message)
    assertFalse(source.canInstall(env))
    assertFalse(Files.exists(root))
    node()
    assertTrue(source.canInstall(env))
  }

  @Test
  fun `a folder that cannot be written is said`() {
    node()
    Files.writeString(root, "a file is in the way")
    assertNull(source.shared.ready(env))
    assertEquals("Could not lay out the Codex adapter: its folder could not be written.", failure()?.message)
  }

  @Test
  fun `j3 ships the pinned file, whole, with its licence and those of what is compiled into it`() {
    fun resource(name: String) = checkNotNull(javaClass.getResourceAsStream("/j3/adapters/codex-acp/$name")) { name }.use { it.readBytes() }
    val code = resource("codex-acp.mjs")
    assertEquals(CODEX_ADAPTER_SHA256, java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(code)))
    val text = code.decodeToString()
    assertTrue("  version: \"$CODEX_ADAPTER_VERSION\"," in text)
    assertTrue("Apache License" in resource("LICENSE").decodeToString())
    val source = resource("SOURCE.txt").decodeToString().lines()
    for (line in listOf(
      "package: @agentclientprotocol/codex-acp@$CODEX_ADAPTER_VERSION", "sha256 of codex-acp.mjs: $CODEX_ADAPTER_SHA256",
      "checksum of the package: sha512-7Xnm2t5fqT2pU3TIzHA1Mck4mZj6yBHO+N0I0JssANxXnmAYG18YSG09BwoY055tFdTAJ+3GHi1RcxO4c1lREA==",
    )) assertTrue(line in source, line)
    val licences = resource("LICENSES.txt").decodeToString()
    val inside = Regex("(?m)^\\s*// node_modules/((?:@[^/\\s]+/)?[^/\\s]+)").findAll(text).map { it.groupValues[1] }.toSet()
    assertTrue(inside.size > 10)
    for (each in inside) assertTrue(Regex("(?m)^${Regex.escape(each)} [0-9.]+ \\(").containsMatchIn(licences), each)
    // What the app starts is this file.
    node()
    val real = ShippedAdapter("codex", "Codex", "codex-acp", CODEX_ADAPTER_VERSION, 20, CODEX_ADAPTER_SHA256, { root })
    assertEquals("$script", real.shared.ready(env)?.last())
    assertArrayEquals(code, Files.readAllBytes(script))
  }
}
