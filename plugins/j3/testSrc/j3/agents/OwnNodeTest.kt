package j3.agents

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

/** j3's own Node.js (#112). Nothing is fetched: the archives and the programs in them are the test's. */
class OwnNodeTest {
  @TempDir lateinit var dir: Path
  private val home get() = dir.resolve("home")
  private val bin get() = Files.createDirectories(dir.resolve("bin"))
  private val env get() = mapOf("PATH" to "$bin")
  private val folder get() = home.resolve("node/$NODE_VERSION")
  private val top = "node-v$NODE_VERSION-darwin-arm64"
  private val node get() = "$folder/bin/node"
  private val cli get() = "$folder/lib/node_modules/npm/bin/npm-cli.js"

  /** A node that notes what it is called with, and does what npm would when it is given npm's script. */
  private fun nodeText(version: String = "v$NODE_VERSION") =
    "#!/bin/sh\necho \"\$PATH|\$*\" >> '$dir/calls'\nif [ \"\$1\" = --version ]; then echo $version; exit 0; fi\n/bin/mkdir -p node_modules/a; echo x > node_modules/a/index.js; echo {} > node_modules/.package-lock.json\n"

  private fun archive(vararg more: ByteArray, version: String = "v$NODE_VERSION", npm: Boolean = true, program: String = nodeText(version)): ByteArray = tarGzOf(
    *listOfNotNull(
      tarEntry("$top/", type = '5', mode = "0000755"), tarEntry("$top/LICENSE", "the licence"), tarEntry("$top/README.md", "read me"),
      tarEntry("$top/include/node/node.h", "a header"), tarEntry("$top/bin/", type = '5', mode = "0000755"), tarEntry("$top/bin/node", program, mode = "0000755"),
      tarEntry("$top/bin/npm", type = '2', link = "../lib/node_modules/npm/bin/npm-cli.js"), tarEntry("$top/bin/npx", type = '2', link = "../lib/node_modules/npm/bin/npx-cli.js"),
      tarEntry("$top/bin/corepack", type = '2', link = "../lib/node_modules/corepack/dist/corepack.js"),
      if (npm) tarEntry("$top/lib/node_modules/npm/bin/npm-cli.js", "npm") else null, tarEntry("$top/lib/node_modules/npm/lib/deep/er.js", "more"),
      tarEntry("$top/lib/node_modules/corepack/dist/corepack.js", "corepack"),
    ).toTypedArray(), *more,
  )

  private var downloads = 0
  private var failsWith: IOException? = null

  /** As the app makes it, with [bytes] for the archive; [sum] what j3 knows of it. */
  private fun own(bytes: ByteArray, sum: String = sha(bytes), running: () -> List<String>? = { listOf("/sbin/launchd") }): OwnNode {
    val pkg = nodePackageFor("Mac OS X", "aarch64")!!.copy(sha256 = sum)
    return OwnNode({ pkg }, { home }) { root, finish, whole ->
      AgentInstaller(root, download = { url, target, read ->
        downloads++
        assertEquals("https://nodejs.org/dist/v$NODE_VERSION/$top.tar.gz", url)
        failsWith?.let { throw it }
        Files.write(target, bytes)
        read(bytes.size.toLong())
      }, running = running, finish = finish, whole = whole)
    }
  }

  private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
  private fun <T : Any> get(install: SharedInstall<T>, said: MutableList<String> = ArrayList()): Result<T> = runBlocking { runCatching { install.command(env) { said += it } } }
  private fun program(name: String, text: String) = Files.writeString(bin.resolve(name), "#!/bin/sh\n$text\n").also { it.toFile().setExecutable(true) }
  private fun names(of: Path) = Files.walk(of).use { all -> all.filter { Files.isRegularFile(it) }.map { "${of.relativize(it)}" }.sorted().toList() }

  @Test
  fun `each system and processor has its official build, and an older system has none`() {
    fun url(os: String, arch: String, version: String? = null, musl: Boolean = false, glibc: String? = null) = nodePackageFor(os, arch, version, musl, glibc)?.archiveUrl?.substringAfterLast('/')
    assertEquals("node-v24.24.0-darwin-arm64.tar.gz", url("Mac OS X", "aarch64", "27.3.0"))
    assertEquals("node-v24.24.0-darwin-x64.tar.gz", url("Mac OS X", "x86_64", "13.5"))
    assertEquals("node-v24.24.0-linux-x64.tar.gz", url("Linux", "amd64", "6.1", glibc = "2.28"))
    assertEquals("node-v24.24.0-linux-arm64.tar.gz", url("Linux", "aarch64", glibc = null))
    assertEquals("node-v24.24.0-win-x64.zip", url("Windows 11", "amd64", "10.0"))
    assertEquals("node-v24.24.0-win-arm64.zip", url("Windows 11", "aarch64"))
    for (none in listOf(url("Linux", "amd64", glibc = "2.17"), url("Linux", "amd64", musl = true), url("Mac OS X", "aarch64", "12.7.6"), url("Linux", "riscv64"), url("FreeBSD", "amd64"))) assertNull(none)
    for ((os, arch) in listOf("Mac OS X" to "aarch64", "Mac OS X" to "x86_64", "Linux" to "amd64", "Linux" to "aarch64", "Windows 11" to "amd64", "Windows 11" to "aarch64")) {
      assertTrue(Regex("[0-9a-f]{64}").matches(nodePackageFor(os, arch)!!.sha256))
    }
  }

  @Test
  fun `the program, npm and the licence are unpacked, with no top folder and no link, and nothing else`() {
    val own = own(archive())
    val said = ArrayList<String>()
    assertNull(own.shared.ready())
    assertNull(own.npm())
    assertEquals(NodeHere.Good(node, NODE_VERSION, own = true), get(own.shared, said).getOrThrow())
    assertEquals(listOf(".j3-archive", ".j3-parts", "LICENSE", "bin/node", "lib/node_modules/npm/bin/npm-cli.js", "lib/node_modules/npm/lib/deep/er.js"), names(folder))
    assertTrue(Files.walk(folder).use { all -> all.noneMatch { Files.isSymbolicLink(it) } })
    assertEquals(listOf("Downloading Node.js 24.24.0 (about 53 MB) for the adapters. This happens once for each version."), said)
    assertEquals(listOf(node, cli), own.npm())
    assertEquals(1, downloads)
    get(own.shared).getOrThrow()
    assertEquals(1, downloads)
  }

  @Test
  fun `another link, or a path that leads outside, refuses the archive and leaves nothing`() {
    for ((what, bad) in listOf(
      "another link" to tarEntry("$top/bin/other", type = '2', link = "node"), "a known name at another place" to tarEntry("bin/npm", type = '2', link = "x"),
      "a hard link by a known name" to tarEntry("$top/bin/npm", type = '1', link = "node"), "outside" to tarEntry("$top/../../evil", "x"), "a whole path" to tarEntry("/evil-j3-test", "x"),
    )) {
      val own = own(archive(bad))
      assertEquals("The Node.js build archive is not safe to unpack. Nothing was installed.", get(own.shared).exceptionOrNull()?.message, what)
      assertFalse(Files.exists(home.resolve("node")) || Files.exists(home.resolve("evil")) || Files.exists(dir.resolve("evil")), what)
    }
  }

  /** A long name as GNU tar writes it, and as the Linux builds have it: an entry of its own before the file, whose own name is cut. */
  private fun longNamed(name: String, content: String): Array<ByteArray> =
    arrayOf(tarEntry("././@LongLink", "$name\u0000", type = 'L'), tarEntry(name.take(100), content))

  @Test
  fun `a file with a name of more than 100 characters is unpacked by its whole name`() {
    val deep = "lib/node_modules/npm/node_modules/${"a".repeat(90)}/index.js"
    get(own(archive(*longNamed("$top/$deep", "deep"), tarEntry("$top/lib/node_modules/npm/after.js", "after"))).shared).getOrThrow()
    assertEquals("deep", Files.readString(folder.resolve(deep)))
    assertEquals("after", Files.readString(folder.resolve("lib/node_modules/npm/after.js")))
  }

  @Test
  fun `a long name that leads outside, belongs to a link or to nothing, or is too long refuses the archive`() {
    val long = "$top/lib/node_modules/npm/${"a".repeat(90)}"
    val name = longNamed(long, "x").first()
    for ((what, bad) in listOf(
      "outside" to longNamed("$top/../../${"evil".repeat(30)}", "x").toList(), "a link" to listOf(name, tarEntry("$top/bin/npm", type = '2', link = "node")),
      "two names" to listOf(name, name, tarEntry("$top/x", "x")), "no file" to listOf(name),
      "too long" to longNamed("$top/lib/node_modules/npm/${"a/".repeat(5000)}x", "x").toList(), "no name" to listOf(tarEntry("././@LongLink", type = 'L'), tarEntry("$top/x", "x")),
    )) {
      assertEquals("The Node.js build archive is not safe to unpack. Nothing was installed.", get(own(archive(*bad.toTypedArray())).shared).exceptionOrNull()?.message, what)
      assertFalse(Files.exists(home.resolve("node")), what)
    }
  }

  @Test
  fun `what lies beside the top folder is not unpacked`() {
    get(own(archive(tarEntry("bin/node", "x"), tarEntry("LICENSE", "of another"))).shared).getOrThrow()
    assertEquals("the licence", Files.readString(folder.resolve("LICENSE")))
  }

  @Test
  fun `the Windows archive gives its program, npm and the licence`() {
    val build = nodePackageFor("Windows 11", "amd64")!!
    val placed = listOf("node.exe", "LICENSE", "README.md", "npm", "npm.cmd", "node_modules/npm/bin/npm-cli.js", "node_modules/corepack/dist/corepack.js").mapNotNull { build.placeOf("node-v$NODE_VERSION-win-x64/$it") }
    assertEquals(listOf("node.exe", "LICENSE", "node_modules/npm/bin/npm-cli.js"), placed)
    // The path of its longest file, 105 characters, under a long name of a user.
    assertTrue("C:\\Users\\${"u".repeat(20)}\\.j3\\node\\$NODE_VERSION\\".length + 105 < 260)
  }

  @Test
  fun `a wrong sum and a failed download say which, leave nothing, and can be tried again`() {
    val wrong = own(archive(), sum = "00".repeat(32))
    val problem = get(wrong.shared).exceptionOrNull() as NodeProblem
    assertEquals(NodeTrouble.CHECK, problem.trouble)
    assertEquals(InstallState.Failed(problem.message!!, NodeTrouble.CHECK), wrong.shared.state.value)
    assertFalse(Files.exists(home.resolve("node")))
    val own = own(archive())
    failsWith = IOException("no network")
    assertEquals("Could not download the Node.js build: no network", get(own.shared).exceptionOrNull()?.message)
    assertEquals(NodeTrouble.DOWNLOAD, (own.shared.state.value as InstallState.Failed).node)
    failsWith = null
    assertEquals(node, get(own.shared).getOrThrow().node)
  }

  @Test
  fun `a build that does not run here is none from then on, and one with no npm is not installed`() {
    val own = own(archive(version = "nothing"))
    assertNotNull(own.build)
    assertEquals(versionWord("node.runsNot"), get(own.shared).exceptionOrNull()?.message)
    assertNull(own.build)
    assertFalse(Files.exists(home.resolve("node")))
    assertEquals(versionWord("node.noNpm"), get(own(archive(npm = false)).shared).exceptionOrNull()?.message)
  }

  @Test
  fun `a first run of more than five seconds, as the antivirus of Windows makes it, is waited for`() {
    val slow = nodeText().replace("then echo", "then /bin/sleep 5.3; echo")
    assertTrue("sleep" in slow)
    val own = own(archive(program = slow))
    assertEquals(NodeHere.Good(node, NODE_VERSION, own = true), get(own.shared).getOrThrow())
  }

  @Test
  fun `what cannot be cleaned up after a failure does not hide the failure`() {
    // A program that holds its folder, as Windows holds one that ran a moment ago: here the folder cannot be written.
    val stuck = "#!/bin/sh\n/bin/chmod 555 \"\$(/usr/bin/dirname \"\$0\")\"\necho v1.0.0\n"
    val own = own(archive(program = stuck))
    try {
      val problem = get(own.shared).exceptionOrNull()
      assertEquals(versionWord("node.runsNot"), problem?.message)
    }
    finally {
      Files.walk(home.resolve("node")).use { all -> all.filter { Files.isDirectory(it) }.forEach { it.toFile().setWritable(true) } }
    }
  }

  @Test
  fun `the next start of j3 looks at the sum and npm's files, and a broken one is fetched anew`() {
    for ((at, breaks) in listOf<() -> Unit>(
      { Files.writeString(Path.of(node), "${Files.readString(Path.of(node))}# changed") }, { Files.delete(folder.resolve("lib/node_modules/npm/lib/deep/er.js")) },
      { Files.delete(folder.resolve(".j3-parts")) }, { Files.delete(Path.of(cli)) }, { Files.writeString(folder.resolve(".j3-archive"), "another") },
    ).withIndex()) {
      get(own(archive()).shared).getOrThrow()
      breaks()
      val next = own(archive())
      assertNull(next.shared.ready(), "$at")
      get(next.shared).getOrThrow()
      assertEquals(at + 2, downloads, "$at")
      assertNotNull(own(archive()).shared.ready(), "$at")
    }
  }

  @Test
  fun `a broken one that a process runs from stays`() {
    get(own(archive()).shared).getOrThrow()
    Files.delete(Path.of(cli))
    val problem = get(own(archive(), running = { listOf("$node /x/index.js") }).shared).exceptionOrNull()
    assertEquals(versionWord("adapter.inUse", "Node.js build"), problem?.message)
    assertTrue(Files.exists(Path.of(node)))
    assertEquals(1, downloads)
  }

  @Test
  fun `Codex takes the Node_js of the computer when it is good, else j3's own, and gets it first`() {
    val own = own(archive())
    val codex = ShippedAdapter("codex", "Codex", "codex-acp", "2.17.0", 20, sha("abc".toByteArray()), { home.resolve("agents") }, own) { "abc".toByteArray() }
    val script = "$home/agents/codex-acp/2.17.0/codex-acp.mjs"
    val here = program("node", "echo v20.1.0")
    assertFalse(codex.needsOwn(env))
    assertEquals(listOf("$here", script), get(codex.shared).getOrThrow())
    assertEquals(NodeHere.Good("$here", "20.1.0"), codex.runsOn(env))
    assertEquals(0, downloads)
    program("node", "echo v18.20.11")
    assertTrue(codex.needsOwn(env) && codex.canInstall(env))
    val said = ArrayList<String>()
    assertEquals(listOf(node, script), get(codex.shared, said).getOrThrow())
    assertEquals(1 to 1, downloads to said.size)
    assertEquals(NodeHere.Good(node, NODE_VERSION, own = true), codex.runsOn(env))
    // One that is installed later is used in its place.
    val later = program("node", "echo v26.8.2.1")
    assertEquals("$later", get(codex.shared).getOrThrow().first())
  }

  private fun claude(own: OwnNode, archive: AgentPackage? = null, archives: () -> Unit = {}) = FetchedAdapter(
    "claude", NpmAdapter("claude-acp", "Claude Code adapter", "1.0.0", "node_modules/a/index.js", 22) { "the $it".toByteArray() }, archive, { AgentStartProblem("$it") },
    { NpmInstaller(home.resolve("agents")) }, { AgentInstaller(home.resolve("agents"), download = { _, _, _ -> archives(); throw IOException("the archive was asked for") }) }, own,
  )
  private val large = AgentPackage("claude-acp", "Claude Code adapter", "1.0.0", "https://example.invalid/agent.zip", "00", "./claude-agent-acp", megabytes = 226)

  @Test
  fun `without a Node_js the adapter of Claude Code comes by the npm of j3's own, and no environment names its folder`() {
    val claude = claude(own(archive()), large) { error("no archive") }
    assertTrue(claude.needsOwn(env))
    assertEquals(listOf(node, "$home/agents/claude-acp/1.0.0/node_modules/a/index.js"), get(claude.shared).getOrThrow())
    val calls = Files.readAllLines(dir.resolve("calls"))
    assertEquals("$bin|$cli ${NPM_ARGUMENTS.joinToString(" ")}", calls.last())
    assertTrue(calls.none { "$home" in it.substringBefore('|') }, "$calls")
    assertEquals(1, downloads)
  }

  @Test
  fun `a good Node_js with no npm gets j3's own for the install, and one with npm downloads nothing`() {
    val here = program("node", "echo v26.8.2")
    val claude = claude(own(archive()))
    assertTrue(claude.needsOwn(env))
    assertEquals("$here", get(claude.shared).getOrThrow().first())
    assertEquals(1, downloads)
    assertFalse(claude.needsOwn(env))
    program("npm", "exit 1")
    assertFalse(claude(own(archive(version = "another"))).needsOwn(env))
  }

  @Test
  fun `the archive comes only where no build runs, and never after a failed download of Node_js`() {
    var archives = 0
    assertTrue(get(claude(OwnNode.NONE, large) { archives++ }.shared).isFailure)
    assertEquals(1, archives)
    failsWith = IOException("no network")
    val claude = claude(own(archive()), large) { archives++ }
    assertEquals("Could not download the Node.js build: no network", get(claude.shared).exceptionOrNull()?.message)
    assertEquals(NodeTrouble.DOWNLOAD, (claude.shared.state.value as InstallState.Failed).node)
    assertEquals(1, archives)
    failsWith = null
    assertTrue(get(claude(own(archive(version = "nothing")), large) { archives++ }.shared).isFailure)
    assertEquals(2, archives)
  }

  @Test
  fun `the end of j3 ends the wait for Node_js`() {
    val began = java.util.concurrent.CountDownLatch(1)
    val pkg = nodePackageFor("Mac OS X", "aarch64")!!
    val own = OwnNode({ pkg }, { home }) { root, finish, whole ->
      AgentInstaller(root, download = { _, _, _ -> began.countDown(); try { Thread.sleep(60_000) } catch (_: InterruptedException) { throw InstallStopped() } }, finish = finish, whole = whole)
    }
    val claude = claude(own, large) { error("the end of j3 is no failure") }
    var problem: Throwable? = null
    val waits = Thread { problem = get(claude.shared).exceptionOrNull() }.apply { start() }
    assertTrue(began.await(10, java.util.concurrent.TimeUnit.SECONDS))
    own.shared.stop(5_000)
    claude.shared.stop(5_000)
    waits.join(5_000)
    assertTrue(problem is InstallStopped, "$problem")
    assertFalse(Files.exists(home.resolve("node")))
  }

  @Test
  fun `npm gets the proxy of j3's settings and the certificates that were accepted, and keeps what the user set`() {
    val none = java.net.ProxySelector.of(null)
    val set = java.net.ProxySelector.of(java.net.InetSocketAddress.createUnresolved("proxy.example", 8080))
    val theirs = mapOf("HTTPS_PROXY" to "http://env:1", "PATH" to "/x")
    fun of(env: Map<String, String>, settings: java.net.ProxySelector, login: Pair<String, String>? = null) = npmEnvironment(env, dir, settings, { _, _ -> login }) { emptyList() }
    assertEquals(theirs + ("NODE_USE_SYSTEM_CA" to "1"), of(theirs, none))
    assertEquals("http://proxy.example:8080", of(theirs, set)["HTTPS_PROXY"])
    assertEquals("http://proxy.example:8080", of(emptyMap(), set)["http_proxy"])
    assertEquals("http://me%40work:a%20b%3A@proxy.example:8080", of(emptyMap(), set, "me@work" to "a b:")["https_proxy"])
    assertEquals("0", of(mapOf("NODE_USE_SYSTEM_CA" to "0"), none)["NODE_USE_SYSTEM_CA"])
    val factory = javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm()).apply { init(null as java.security.KeyStore?) }
    val one = (factory.trustManagers.first() as javax.net.ssl.X509TrustManager).acceptedIssuers.first()
    val file = npmEnvironment(emptyMap(), dir, none, { _, _ -> null }) { listOf(one) }.getValue("NODE_EXTRA_CA_CERTS")
    val read = Files.newInputStream(Path.of(file)).use { java.security.cert.CertificateFactory.getInstance("X.509").generateCertificates(it) }
    assertEquals(listOf(one), read.toList())
    assertEquals("/mine", npmEnvironment(mapOf("NODE_EXTRA_CA_CERTS" to "/mine"), dir, none, { _, _ -> null }) { listOf(one) }["NODE_EXTRA_CA_CERTS"])
  }
}

/** One entry of a tar archive as the first tar writes it: [type] `0` a file, `5` a folder, `1` and `2` links. */
internal fun tarEntry(name: String, content: String = "", mode: String = "0000644", type: Char = '0', link: String = "", prefix: String = "", size: Int = content.toByteArray().size): ByteArray {
  val header = ByteArray(512)
  fun put(at: Int, text: String) = text.toByteArray().copyInto(header, at)
  put(0, name); put(100, mode); put(124, "%011o".format(size)); put(156, "$type"); put(157, link); put(257, "ustar"); put(263, "00"); put(345, prefix)
  put(148, "        ")
  put(148, "%06o".format(header.sumOf { it.toInt() and 0xFF }) + "\u0000 ")
  val bytes = content.toByteArray()
  return header + bytes + ByteArray((512 - bytes.size % 512) % 512)
}

internal fun tarGzOf(vararg entries: ByteArray, end: ByteArray = ByteArray(1024)): ByteArray {
  val bytes = java.io.ByteArrayOutputStream()
  java.util.zip.GZIPOutputStream(bytes).use { out -> entries.forEach(out::write); out.write(end) }
  return bytes.toByteArray()
}
