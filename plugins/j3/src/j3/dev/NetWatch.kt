package j3.dev

import com.intellij.openapi.application.ApplicationManager
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/** One address this process was about to connect to, and the code that asked for it ([askerOf]). */
internal data class NetAsk(val host: String, val port: Int, val by: String)

/**
 * The host, in small letters, and the port of an address the proxy selector is asked about: `https://host/…`,
 * `http://host:8080/…`, and `socket://host:port` for a plain socket. Null for an address that names no host.
 */
internal fun addressAsked(uri: URI): Pair<String, Int>? {
  val host = uri.host?.takeIf { it.isNotEmpty() }?.lowercase() ?: return null
  val port = when {
    uri.port > 0 -> uri.port
    uri.scheme.equals("https", ignoreCase = true) || uri.scheme.equals("wss", ignoreCase = true) -> 443
    uri.scheme.equals("http", ignoreCase = true) || uri.scheme.equals("ws", ignoreCase = true) -> 80
    else -> 0
  }
  return host to port
}

/** Whether [host] is this machine itself: nothing leaves it on the way there. */
internal fun ownMachine(host: String): Boolean {
  val name = host.lowercase().removePrefix("[").removeSuffix("]")
  return name == "localhost" || name == "::1" || name == "0:0:0:0:0:0:0:1" || name == "0.0.0.0" || name.startsWith("127.")
}

private val RUNTIME_FRAMES = listOf("java.", "javax.", "sun.", "jdk.", "kotlin.", "kotlinx.")
private val PLATFORM_FRAMES = listOf("com.intellij.", "com.jetbrains.", "org.jetbrains.", "git4idea.", "org.intellij.")

/** The platform's own plumbing of a request: every request goes through it, so it says nothing of who asked. */
private val PLUMBING_FRAMES = listOf("com.intellij.util.io.", "com.intellij.util.net.", "com.intellij.util.proxy.", "com.intellij.platform.util.http.", "com.intellij.openapi.progress.")

/**
 * Who asked, from the [frames] of the thread that asked, the innermost first, each `package.Class.method`: the first
 * frame of j3 that is not this recorder, else the first of the platform that is not its plumbing of requests, else
 * the first that is not the runtime's or a coroutine's; `?` when there is none.
 */
internal fun askerOf(frames: List<String>): String {
  frames.firstOrNull { it.startsWith("j3.") && !it.startsWith("j3.dev.NetWatch") }?.let { return it }
  frames.firstOrNull { frame -> PLATFORM_FRAMES.any { frame.startsWith(it) } && PLUMBING_FRAMES.none { frame.startsWith(it) } }?.let { return it }
  return frames.firstOrNull { frame -> RUNTIME_FRAMES.none { frame.startsWith(it) } && !frame.startsWith("j3.dev.NetWatch") && PLUMBING_FRAMES.none { frame.startsWith(it) } } ?: "?"
}

private val INTERPRETERS = setOf("node", "bun", "deno", "python", "python3", "Python", "sh", "bash", "zsh", "env", "perl", "ruby")
private val PLAIN_FOLDERS = setOf("dist", "bin", "lib", "src", "build", "out", "libexec")
private val PLAIN_SCRIPTS = setOf("index", "main", "cli")

/**
 * The program of a command line and what it was given: for a script run by an interpreter (`node …/codex.js
 * app-server`) the script, named without `.js`, and what follows it. A script called `index`, `main` or `cli` is
 * named by its package's folder (`…/codex-acp/dist/index.js` is `codex-acp`).
 */
private fun programOf(command: String): Pair<String, List<String>>? {
  val words = command.trim().split(' ').filter { it.isNotEmpty() }
  val first = words.firstOrNull()?.substringAfterLast('/') ?: return null
  val script = words.getOrNull(1)?.takeIf { first in INTERPRETERS && !it.startsWith("-") && ('/' in it || it.endsWith(".js") || it.endsWith(".py")) } ?: return first to words.drop(1)
  val parts = script.split('/').filter { it.isNotEmpty() }
  val name = parts.last().substringBeforeLast('.')
  val named = if (name in PLAIN_SCRIPTS) parts.dropLast(1).lastOrNull { it !in PLAIN_FOLDERS } ?: name else name
  return named to words.drop(2)
}

/**
 * A started program as the line names it: the name of its file and its first argument (of a path its last name, 40
 * characters at most); for a script run by an interpreter, the interpreter, the script and the script's first argument.
 */
internal fun childNamed(command: String): String {
  val words = command.trim().split(' ').filter { it.isNotEmpty() }
  if (words.isEmpty()) return ""
  val file = words.first().substringAfterLast('/')
  val (program, rest) = programOf(command) ?: return ""
  val first = rest.firstOrNull()?.let { if (it.startsWith("/")) it.substringAfterLast('/') else it }?.take(40)
  return listOfNotNull(file.takeIf { it != program }, program, first?.takeIf { it.isNotEmpty() }).joinToString(" ")
}

private val GIT_ONLINE = setOf("fetch", "pull", "push", "clone", "ls-remote", "remote-https", "remote-http", "fetch-pack", "send-pack")
private val ALWAYS_ONLINE = setOf("npx", "npm", "pnpm", "yarn", "bunx", "uvx", "curl", "wget", "ssh", "scp", "git-remote-https", "git-remote-http", "pip", "pip3")
private val AGENT_PROGRAMS = setOf("codex", "claude")
private val ONLY_SAYS = setOf("--version", "-v", "-V", "--help", "-h", "version", "help")

/** The adapters and the other vendors' programs that speak the agent protocol: each is an agent's own program, started for a handshake or for a thread. */
private val ACP_PROGRAMS = setOf("codex-acp", "claude-agent-acp", "gemini", "opencode", "copilot", "agy")

/**
 * Whether the program of [command] goes online by itself: a fetching `git` (its subcommand is looked for past its
 * options and their values), a package runner, `curl` and `ssh`, and the program of Claude or Codex started with
 * anything but a question about itself (`--version`, `--help`).
 */
internal fun goesOnline(command: String): Boolean {
  val (program, rest) = programOf(command) ?: return false
  return when {
    program in ALWAYS_ONLINE -> true
    program == "git" -> {
      var index = 0
      while (index < rest.size && rest[index].startsWith("-")) index += if (rest[index] == "-c" || rest[index] == "-C") 2 else 1
      rest.getOrNull(index) in GIT_ONLINE
    }
    program in AGENT_PROGRAMS -> rest.firstOrNull() !in ONLY_SAYS
    else -> false
  }
}

/**
 * Whether [command] starts an agent's adapter, or another vendor's program in its agent mode: what a check of an
 * agent starts for its handshake, from the disk. What such a program does online is its own, and is not seen from here.
 */
internal fun startsAgent(command: String): Boolean {
  val (program, rest) = programOf(command) ?: return false
  return program in ACP_PROGRAMS && rest.none { it in ONLY_SAYS }
}

/**
 * The one line of `net-watch`. It ends with `hosts=[…]`: every host this process was about to connect to, with its
 * port and who asked first. Before it: how long was watched, which recorders ran, the [notes] of the command, how
 * often this machine itself was asked ([local]), the programs that were started (file and first argument, counted),
 * those of them that go online by themselves ([goesOnline]), and the agents' own programs among them ([startsAgent]).
 */
internal fun netWatchLine(watchedSeconds: Long, recorders: List<String>, asked: List<NetAsk>, local: Int, children: List<String>, notes: List<String>): String {
  val hosts = asked.groupBy { it.host to it.port }.toSortedMap(compareBy({ it.first }, { it.second })).map { (at, asks) -> "${at.first}:${at.second}<-${asks.first().by}" }
  val started = children.map { childNamed(it) }.filter { it.isNotEmpty() }.groupingBy { it }.eachCount().toSortedMap().map { (name, count) -> "$name ×$count" }
  val online = children.filter { goesOnline(it) }.map { childNamed(it) }.distinct().sorted()
  val agents = children.filter { startsAgent(it) }.map { childNamed(it) }.distinct().sorted()
  return (listOf("watched=${watchedSeconds}s", "recorders=$recorders") + notes + listOf("local=$local", "children=$started", "agents=$agents", "online=$online", "hosts=$hosts")).joinToString(" ")
}

/**
 * Dev home only: every address this process was about to connect to since j3 started, and every program it
 * started. Three recorders, none of them a library:
 *
 * - `proxy`: a proxy selector registered with the platform's own ([com.intellij.util.net.JdkProxyCustomizer]), which
 *   is the JVM's default. The JDK asks it before `HttpURLConnection`, `java.net.http.HttpClient` and a plain
 *   `java.net.Socket` connect, whether or not the connection is made then. It answers "not mine", so nothing changes.
 * - `http`: the JDK's own log of `HttpURLConnection` ([HostsAsked]).
 * - `jfr`: the JDK's flight recorder, read inside this process: a socket that connected or was written to (also a
 *   channel, which asks no proxy selector), and each program that was started, with its command line.
 *
 * Programs started by a started program are looked for a few times a second, by their process: `npx` starts `node`.
 * What a program does online is not seen from here. Only hosts, ports, names of classes and command lines are kept,
 * in memory, and of a command line only [childNamed] is ever written.
 */
internal object NetWatch {
  private val asked = ConcurrentLinkedQueue<NetAsk>()
  private val seen = ConcurrentHashMap.newKeySet<String>()
  private val local = AtomicInteger()
  private val children = ConcurrentLinkedQueue<String>()
  private val pids = ConcurrentHashMap.newKeySet<Long>()
  private val recorders = java.util.concurrent.CopyOnWriteArrayList<String>()
  @Volatile private var startedAt = 0L
  // Held: each recorder stays in place for as long as the app runs.
  private var held: List<Any> = emptyList()

  private fun frames(trace: Array<StackTraceElement>): List<String> = trace.map { "${it.className}.${it.methodName}" }

  private fun record(host: String, port: Int, frames: () -> List<String>) {
    if (ownMachine(host)) {
      local.incrementAndGet()
      return
    }
    if (seen.add("$host:$port")) asked += NetAsk(host, port, askerOf(frames()))
  }

  private val selector = object : ProxySelector() {
    override fun select(uri: URI?): List<Proxy> {
      try {
        uri?.let(::addressAsked)?.let { (host, port) -> record(host, port) { frames(Throwable().stackTrace) } }
      }
      catch (_: Throwable) {
      }
      // Not this selector's: the platform's own answers.
      return emptyList()
    }

    override fun connectFailed(uri: URI?, address: SocketAddress?, error: java.io.IOException?) {}
  }

  @Synchronized
  fun install(): Boolean {
    if (startedAt != 0L) return false
    startedAt = System.currentTimeMillis()
    val keep = ArrayList<Any>()
    try {
      keep += com.intellij.util.net.JdkProxyCustomizer.getInstance().customizeProxySelector(selector)
      recorders += "proxy"
    }
    catch (_: Throwable) {
    }
    if (HostsAsked.install() || HostsAsked.installed) recorders += "http"
    try {
      keep += flightRecorder()
      recorders += "jfr"
    }
    catch (_: Throwable) {
      // No flight recorder in this runtime: the two above and the look at the processes stay.
    }
    val looking = Thread({
      while (true) {
        try {
          ProcessHandle.current().descendants().forEach { handle ->
            if (pids.add(handle.pid())) {
              val info = handle.info()
              val line = (listOfNotNull(info.command().orElse(null)) + info.arguments().map { it.toList() }.orElse(emptyList()).take(16)).joinToString(" ")
              if (line.isNotBlank()) children += line
            }
          }
          Thread.sleep(150)
        }
        catch (_: InterruptedException) {
          return@Thread
        }
        catch (_: Throwable) {
        }
      }
    }, "j3-net-watch")
    looking.isDaemon = true
    looking.start()
    recorders += "processes"
    held = keep
    return true
  }

  /** The flight recorder's events of sockets and of started programs, as they come. Fails where the runtime has none. */
  private fun flightRecorder(): Any {
    val stream = jdk.jfr.consumer.RecordingStream()
    for (name in listOf("jdk.SocketConnect", "jdk.SocketConnectFailed", "jdk.SocketWrite", "jdk.SocketRead")) {
      stream.enable(name).withThreshold(java.time.Duration.ZERO).withStackTrace()
      stream.onEvent(name) { event ->
        try {
          val host = (if (event.hasField("host")) event.getString("host") else null)?.takeIf { it.isNotEmpty() }
                     ?: (if (event.hasField("address")) event.getString("address") else null)?.takeIf { it.isNotEmpty() }
          val port = if (event.hasField("port")) event.getInt("port") else 0
          if (host != null) record(host.lowercase(), port) { event.stackTrace?.frames?.map { "${it.method.type.name}.${it.method.name}" }.orEmpty() }
        }
        catch (_: Throwable) {
        }
      }
    }
    stream.enable("jdk.ProcessStart")
    stream.onEvent("jdk.ProcessStart") { event ->
      try {
        val pid = if (event.hasField("pid")) event.getLong("pid") else -1L
        val command = if (event.hasField("command")) event.getString("command") else null
        if (!command.isNullOrBlank() && (pid < 0 || pids.add(pid))) children += command
      }
      catch (_: Throwable) {
      }
    }
    stream.startAsync()
    return stream
  }

  val installed: Boolean get() = startedAt != 0L

  /** The line of now ([netWatchLine]), with [notes] of whoever asks. The flight recorder hands its events over about once a second: asked after a wait of two. */
  fun line(notes: List<String>): String {
    val known = HashSet(asked.map { it.host })
    // What only the log of the JDK's connection saw: its port and its asker are not known there.
    val logged = HostsAsked.asked().filter { it !in known && !ownMachine(it) }.map { NetAsk(it, 0, HostsAsked.askers()[it]?.ifEmpty { null } ?: "?") }
    return netWatchLine((System.currentTimeMillis() - startedAt) / 1000, recorders.toList(), asked.toList() + logged, local.get(), children.toList(), notes)
  }
}

/** Puts [NetWatch] in place as the app starts, in an internal build running on the dev home only: what is asked before a window opens is seen too. */
internal class NetWatchStarter : com.intellij.ide.ApplicationInitializedListener {
  override suspend fun execute() {
    if (!ApplicationManager.getApplication().isInternal) return
    if (devHomeProblem(System.getProperty("j3.home"), System.getProperty("user.home")) != null) return
    NetWatch.install()
  }
}

/** The seconds `net-watch [seconds]` sits for, 45 without a number and 600 at most; null for any other command. */
internal fun netWatchSeconds(command: String): Int? {
  if (command != "net-watch" && !command.startsWith("net-watch ")) return null
  val asked = command.removePrefix("net-watch").trim()
  if (asked.isEmpty()) return 45
  return asked.toIntOrNull()?.coerceIn(0, 600)
}

/** The remote `net-watch` gives the dev repository: its host does not exist. */
internal const val NET_WATCH_REMOTE = "j3watch"
internal const val NET_WATCH_REMOTE_URL = "https://net-watch.j3.invalid/watch/watch.git"

/** The files `net-watch` writes to the dev repository and opens: one of each language whose plugin could ask a server by itself. */
internal val NET_WATCH_FILES: Map<String, String> = linkedMapOf(
  "package.json" to "{\n  \"name\": \"net-watch\",\n  \"version\": \"1.0.0\"\n}\n",
  ".github/workflows/ci.yaml" to "name: ci\non: [push]\njobs:\n  build:\n    runs-on: ubuntu-latest\n    steps:\n      - uses: actions/checkout@v4\n",
  "src/watch/watch.py" to "import json\n\n\ndef watch():\n    return json.dumps({})\n",
  "src/watch/Watch.kt" to "package watch\n\nclass Watch(val name: String)\n",
  // A script that names a library in a repository on a host that does not exist: whatever resolves it is seen asking.
  "src/watch/watch.main.kts" to "@file:Repository(\"https://kts-watch.j3.invalid/maven\")\n@file:DependsOn(\"invalid.j3:kts-watch:1.0\")\n\nprintln(\"watch\")\n",
  "src/watch/Watching.java" to "package watch;\n\npublic class Watching {\n  public String name() { return \"watch\"; }\n}\n",
)
