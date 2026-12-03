package j3.dev

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NetWatchTest {
  @Test
  fun `the host and the port of an address the proxy selector is asked about`() {
    assertEquals("pypi.org" to 443, addressAsked(java.net.URI("https://pypi.org/simple/")))
    assertEquals("schemastore.org" to 80, addressAsked(java.net.URI("http://schemastore.org/api/json/catalog.json")))
    assertEquals("example.org" to 8443, addressAsked(java.net.URI("https://Example.org:8443/x")))
    // A plain socket asks with `socket://host:port`.
    assertEquals("github.com" to 22, addressAsked(java.net.URI("socket://github.com:22")))
    assertNull(addressAsked(java.net.URI("file:///tmp/x")))
    assertNull(addressAsked(java.net.URI("mailto:someone")))
  }

  @Test
  fun `this machine itself is no host that was asked`() {
    for (own in listOf("localhost", "127.0.0.1", "127.0.1.1", "::1", "[::1]", "0:0:0:0:0:0:0:1", "0.0.0.0", "LOCALHOST")) assertTrue(ownMachine(own), own)
    for (other in listOf("pypi.org", "10.0.0.1", "192.168.1.1", "localhost.example.org", "")) assertFalse(ownMachine(other), other)
  }

  @Test
  fun `who asked is the first frame of j3, else the first of the platform that is not its own plumbing of requests`() {
    val frames = listOf(
      "j3.dev.NetWatch.record", "java.net.ProxySelector.select", "sun.net.www.protocol.http.HttpURLConnection.plainConnect0",
      "com.intellij.util.io.HttpRequests.process", "com.intellij.util.net.IdeProxySelector.select",
      "com.jetbrains.python.packaging.pip.PyPiPackageCache.reload", "com.intellij.openapi.progress.Task.run",
    )
    assertEquals("com.jetbrains.python.packaging.pip.PyPiPackageCache.reload", askerOf(frames))
    assertEquals("j3.agents.AgentInstaller.install", askerOf(listOf("jdk.internal.net.http.HttpClientImpl.send", "j3.agents.AgentInstaller.install", "com.intellij.x.Y.z")))
    assertEquals("git4idea.fetch.GitFetchSupport.fetch", askerOf(listOf("java.net.Socket.connect", "git4idea.fetch.GitFetchSupport.fetch")))
    // Nothing of j3 or of the platform in it: the first frame that is not the runtime's.
    assertEquals("io.netty.channel.Bootstrap.connect", askerOf(listOf("java.net.Socket.connect", "io.netty.channel.Bootstrap.connect")))
    assertEquals("?", askerOf(listOf("java.net.Socket.connect", "kotlinx.coroutines.DispatchedTask.run")))
  }

  @Test
  fun `a started program is named by its file and its first argument, and nothing else of its line`() {
    assertEquals("git fetch", childNamed("/usr/bin/git fetch --all --prune"))
    assertEquals("npx --prefer-offline", childNamed("/opt/homebrew/bin/npx --prefer-offline -y @agentclientprotocol/codex-acp@2.12.1"))
    assertEquals("codex --version", childNamed("/Users/someone/.local/bin/codex --version"))
    assertEquals("gh", childNamed("/Users/someone/dev/gh"))
    // A script run by an interpreter: the interpreter, the script and the script's first argument. `index.js` is named by its package.
    assertEquals("node codex-acp", childNamed("/usr/local/bin/node /Users/someone/.npm/_npx/abc/node_modules/@agentclientprotocol/codex-acp/dist/index.js"))
    assertEquals("node codex app-server", childNamed("/usr/local/bin/node /opt/homebrew/lib/node_modules/@openai/codex/bin/codex.js app-server"))
    assertEquals("node gemini --acp", childNamed("node /opt/homebrew/bin/gemini --acp"))
    assertEquals("node --max-old-space-size=12288", childNamed("/usr/local/bin/node --max-old-space-size=12288 /x/y.js"))
    // A first argument that is a path gives its last name only; a long one is cut.
    assertEquals("cat hosts", childNamed("/bin/cat /etc/hosts"))
    assertEquals("env " + "a".repeat(40), childNamed("/usr/bin/env " + "a".repeat(90)))
    assertEquals("", childNamed("  "))
  }

  @Test
  fun `the programs that can go online by themselves are named apart`() {
    assertTrue(goesOnline("/usr/bin/git -c core.quotepath=false fetch origin"))
    assertTrue(goesOnline("/usr/bin/git ls-remote origin"))
    assertTrue(goesOnline("/usr/bin/git push"))
    assertTrue(goesOnline("/opt/homebrew/bin/npx --prefer-offline -y x"))
    assertTrue(goesOnline("/usr/local/bin/npm view x"))
    assertTrue(goesOnline("/Users/someone/bin/codex app-server"))
    assertTrue(goesOnline("/usr/bin/curl https://example.org"))
    assertTrue(goesOnline("/usr/bin/ssh git@example.org"))
    assertTrue(goesOnline("/usr/local/bin/node /opt/homebrew/lib/node_modules/@openai/codex/bin/codex.js app-server"))
    // The platform's git, with its options first, however many.
    assertTrue(goesOnline("/usr/bin/git -c credential.helper= -c core.quotepath=false -c log.showSignature=false -c core.commentChar= fetch origin --progress"))
    // What only reads the disk, or says its own version.
    assertFalse(goesOnline("/usr/local/bin/node /opt/homebrew/lib/node_modules/@openai/codex/bin/codex.js --version"))
    assertFalse(goesOnline("/usr/bin/git status --porcelain"))
    assertFalse(goesOnline("/usr/bin/git -C /tmp/fetch-notes log -1"))
    assertFalse(goesOnline("/Users/someone/bin/codex --version"))
    assertFalse(goesOnline("/Users/someone/bin/codex --help"))
    assertFalse(goesOnline("/Users/someone/bin/claude --version"))
    assertFalse(goesOnline("/Users/someone/.j3-dev/p11/gh pr list"))
    assertFalse(goesOnline("/bin/zsh -l -c env"))
  }

  @Test
  fun `an agent's adapter and another vendor's program in its agent mode are named apart, not their questions about themselves`() {
    assertTrue(startsAgent("/usr/local/bin/node /Users/someone/.npm/_npx/abc/node_modules/@agentclientprotocol/codex-acp/dist/index.js"))
    assertTrue(startsAgent("/Users/someone/.j3/agents/claude-acp/0.112.0/claude-agent-acp"))
    assertTrue(startsAgent("/Users/someone/bin/agy acp"))
    assertTrue(startsAgent("node /opt/homebrew/bin/gemini --acp"))
    assertFalse(startsAgent("/Users/someone/bin/agy acp --help"))
    assertFalse(startsAgent("/Users/someone/bin/agy --version"))
    assertFalse(startsAgent("node /opt/homebrew/bin/gemini --help"))
    assertFalse(startsAgent("/usr/bin/git status"))
  }

  @Test
  fun `the line ends with the hosts, each with its port and who asked, and counts the programs`() {
    val line = netWatchLine(
      watchedSeconds = 93, recorders = listOf("proxy", "http", "jfr"),
      asked = listOf(NetAsk("pypi.org", 443, "com.jetbrains.python.packaging.pip.PyPiPackageCache.reload"), NetAsk("pypi.org", 443, "x.Y.z"), NetAsk("github.com", 443, "j3.agents.AgentInstaller.install")),
      local = 4,
      children = listOf("/usr/bin/git status", "/usr/bin/git status", "/usr/bin/git fetch origin", "/Users/someone/bin/codex --version", "/Users/someone/bin/agy acp"),
      notes = listOf("jsonRemote=false"),
    )
    assertEquals(
      "watched=93s recorders=[proxy, http, jfr] jsonRemote=false local=4 children=[agy acp ×1, codex --version ×1, git fetch ×1, git status ×2] agents=[agy acp] online=[git fetch] " +
      "hosts=[github.com:443<-j3.agents.AgentInstaller.install, pypi.org:443<-com.jetbrains.python.packaging.pip.PyPiPackageCache.reload]",
      line,
    )
    assertTrue(netWatchLine(1, emptyList(), emptyList(), 0, emptyList(), emptyList()).endsWith("children=[] agents=[] online=[] hosts=[]"))
  }
}
