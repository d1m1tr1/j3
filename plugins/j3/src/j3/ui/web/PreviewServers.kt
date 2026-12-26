package j3.ui.web

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.util.SystemInfoRt
import j3.sessions.ThreadSessions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

internal data class PreviewRoot(val threadId: String, val pid: Long, val started: Instant, val agent: Boolean)
internal data class Listener(val pid: Long, val port: Int, val program: String)
internal data class FoundServer(val listener: Listener, val threadId: String?, val agent: Boolean = false) {
  val short = "localhost:" + listener.port
  val address = "http://$short"
}

/** lsof -Fpcn supplies a process, its short program name and one or more socket names. */
internal fun lsofListeners(text: String): List<Listener> {
  val found = linkedSetOf<Listener>()
  var pid: Long? = null
  var command = ""
  for (line in text.lineSequence()) {
    val value = line.drop(1)
    when (line.firstOrNull()) {
      'p' -> {
        pid = value.toLongOrNull()?.takeIf { it > 0 }
        command = ""
      }
      'c' -> command = programName(value)
      'n' -> {
        val owner = pid ?: continue
        val port = value.substringAfterLast(':').toIntOrNull()?.takeIf { it in 1..65535 } ?: continue
        val host = value.substringBeforeLast(':')
        if (host !in setOf("*", "[::]", "0.0.0.0") && !loopbackName(host)) continue
        found += Listener(owner, port, command)
      }
    }
  }
  return found.toList()
}

/** The short name of a program for the list, or nothing when it is no plain name. */
private fun programName(value: String): String = value.takeIf { it.length in 1..48 && it.all { c -> c.isLetterOrDigit() || c in "_-+." } } ?: ""

/** The sockets that wait for calls to this computer, from `/proc/net/tcp` or `tcp6` of Linux: the number of each and its port. */
internal fun procListeners(text: String): Map<Long, Int> = text.lineSequence().mapNotNull { line ->
  val words = line.trim().split(Regex("\\s+"))
  if (words.size < 10 || words[3] != "0A") return@mapNotNull null
  val host = words[1].substringBefore(':')
  // Each four bytes are written as one number of a little-endian processor: 127.0.0.1 is 0100007F.
  val here = host.all { it == '0' } || host == "00000000000000000000000001000000" ||
             host.endsWith("7F") && (host.length == 8 || host.startsWith("0000000000000000FFFF0000"))
  val port = words[1].substringAfter(':').toIntOrNull(16)?.takeIf { it in 1..65535 }
  val socket = words[9].toLongOrNull()?.takeIf { it > 0 }
  if (here && port != null && socket != null) socket to port else null
}.toMap()

/** The process and the port of each program that waits for calls to this computer, from `netstat -ano` in any language of Windows. */
internal fun netstatListeners(text: String): Set<Pair<Long, Int>> = text.lineSequence().mapNotNull { line ->
  val words = line.trim().split(Regex("\\s+"))
  // The word for the state is in the language of the system; that nobody is at the other end is not.
  if (words.size < 5 || words[0] != "TCP" || words[2] !in setOf("0.0.0.0:0", "[::]:0")) return@mapNotNull null
  val host = words[1].substringBeforeLast(':')
  if (host !in setOf("0.0.0.0", "[::]") && !loopbackName(host)) return@mapNotNull null
  val port = words[1].substringAfterLast(':').toIntOrNull()?.takeIf { it in 1..65535 } ?: return@mapNotNull null
  val pid = words.last().toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
  pid to port
}.toSet()

internal fun loopbackName(value: String): Boolean {
  val host = value.lowercase().removeSuffix(".")
  if (host == "localhost" || host.endsWith(".localhost") || host == "::1" || host == "[::1]") return true
  val octets = host.split('.')
  return octets.size == 4 && octets.first() == "127" && octets.all {
    it.length in 1..3 && it.toIntOrNull()?.let { n -> n in 0..255 && n.toString() == it } == true
  }
}

/** Browser search is separate. A preview must have a valid HTTP address. */
internal fun previewAddress(text: String): String? {
  val input = text.trim()
  if (input.startsWith('/') || input.isBlank() || input.any { it.isWhitespace() }) return null
  val address = when {
    input == "::1" -> "http://[::1]"
    "://" in input -> browserUrl(input)
    else -> {
      val name = input.substringBefore('/').substringBefore('?').substringBefore('#')
      if (name.substringBefore(':').lowercase() in setOf("data", "file", "javascript", "mailto", "about", "chrome", "j3")) return null
      val local = loopbackName(name.substringBefore(':')) || name.startsWith("[::1]")
      browserUrl((if (local) "http://" else "https://") + input)
    }
  } ?: return null
  val host = URI(address).host
  return address.takeUnless { host.removeSuffix(".") in listOf("0.0.0.0", "[::]") || '%' in host }
}

internal fun offerFor(found: List<FoundServer>, threadId: String, hidden: Set<String>): FoundServer? =
  found.filter { it.threadId == threadId && it.address !in hidden }.minByOrNull { it.listener.port }

internal fun pickerGroups(found: List<FoundServer>, threadId: String): List<Pair<String, List<FoundServer>>> {
  val ordered = found.sortedBy { it.listener.port }
  return listOf(
    "This thread" to ordered.filter { it.threadId == threadId },
    "Other threads" to ordered.filter { it.threadId != null && it.threadId != threadId },
    "Not started by a thread" to ordered.filter { it.threadId == null },
  ).filter { it.second.isNotEmpty() }
}

internal fun serverNote(server: FoundServer, threadId: String, title: (String) -> String?): String {
  val program = server.listener.program.ifBlank { "Server" }
  val owner = server.threadId ?: return program + ", pid " + server.listener.pid
  if (owner == threadId) return program
  return listOfNotNull(title(owner), program).joinToString(" · ")
}

/** Record only process identity. Never read a command line or the process environment. */
internal object PreviewRoots {
  val processes = ConcurrentHashMap<Long, PreviewRoot>()

  fun started(threadId: String, process: Process, agent: Boolean = false) {
    try {
      if (!process.isAlive) return
      val handle = ProcessHandle.of(process.pid()).orElse(null) ?: return
      val instant = handle.info().startInstant().orElse(null) ?: return
      if (!process.isAlive) return
      val root = PreviewRoot(threadId, handle.pid(), instant, agent)
      processes[root.pid] = root
      handle.onExit().whenComplete { _, _ -> processes.remove(root.pid, root) }
    }
    catch (_: UnsupportedOperationException) {}
    catch (_: SecurityException) {}
  }
}

internal data class ProcessTree(val started: Map<Long, Instant?>, val owners: Map<Long, PreviewRoot>)

/** Include a process only if its id and start still agree. A child of j3 without a known thread stays out. */
private fun processTree(roots: List<PreviewRoot>): ProcessTree {
  val children = ProcessHandle.current().descendants().use { stream -> stream.toList() }
  val started = children.associate { it.pid() to it.info().startInstant().orElse(null) }
  val owners = mutableMapOf<Long, PreviewRoot>()
  for (root in roots.sortedBy { it.started }) {
    if (started[root.pid] != root.started) continue
    val handle = ProcessHandle.of(root.pid).orElse(null) ?: continue
    if (handle.info().startInstant().orElse(null) != root.started) continue
    owners.putIfAbsent(root.pid, root)
    handle.descendants().use { stream ->
      stream.forEach { child ->
        val born = child.info().startInstant().orElse(null)
        if (born != null && started[child.pid()] == born) owners.putIfAbsent(child.pid(), root)
      }
    }
  }
  return ProcessTree(started, owners)
}

private suspend fun listeners(): List<Listener>? = when {
  SystemInfoRt.isLinux -> linuxListeners()
  SystemInfoRt.isWindows -> windowsListeners()
  else -> macListeners()
}

/** Whether [process] is one of this user: Windows and Linux say so only of those. */
private fun mine(process: ProcessHandle): Boolean {
  val self = ProcessHandle.current().info().user().orElse(null) ?: return false
  return process.info().user().orElse(null) == self
}

/** The sockets of Linux from its own files: `lsof` is not on every Linux. */
private fun linuxListeners(): List<Listener>? {
  val sockets = HashMap<Long, Int>()
  for (name in listOf("tcp", "tcp6")) {
    val file = Path.of("/proc/net", name)
    if (Files.exists(file)) sockets += procListeners(Files.readString(file))
  }
  if (sockets.isEmpty()) return emptyList()
  val found = linkedSetOf<Listener>()
  ProcessHandle.allProcesses().use { all ->
    for (process in all) {
      if (!mine(process)) continue
      try {
        val folder = Path.of("/proc", process.pid().toString())
        val ports = Files.newDirectoryStream(folder.resolve("fd")).use { open ->
          open.mapNotNull { file ->
            // One that was closed meanwhile tells nothing, and the others still count.
            val target = try { Files.readSymbolicLink(file).toString() } catch (_: IOException) { return@mapNotNull null }
            if (target.startsWith("socket:[")) sockets[target.removePrefix("socket:[").removeSuffix("]").toLongOrNull()] else null
          }.toSet()
        }
        if (ports.isEmpty()) continue
        val name = programName(Files.readString(folder.resolve("comm")).trim())
        ports.forEach { found += Listener(process.pid(), it, name) }
      }
      catch (_: IOException) {} // It ended, or keeps its files to itself.
      catch (_: java.nio.file.DirectoryIteratorException) {}
    }
  }
  return found.toList()
}

private suspend fun windowsListeners(): List<Listener>? {
  val netstat = Path.of(System.getenv("SystemRoot") ?: return null, "System32", "netstat.exe")
  val text = listing(ProcessBuilder(netstat.toString(), "-ano")) ?: return null
  return netstatListeners(text).mapNotNull { (pid, port) ->
    val process = ProcessHandle.of(pid).orElse(null)?.takeIf(::mine) ?: return@mapNotNull null
    val program = process.info().command().orElse("").substringAfterLast('\\')
    Listener(pid, port, programName(if (program.endsWith(".exe", ignoreCase = true)) program.dropLast(4) else program))
  }
}

private suspend fun macListeners(): List<Listener>? {
  val user = System.getProperty("user.name") ?: return null
  if (!user.matches(Regex("[A-Za-z0-9_.][A-Za-z0-9_.-]{0,254}"))) return null
  return listing(ProcessBuilder(j3.sessions.lsofProgram(), "-nP", "-a", "-u", user, "-iTCP", "-sTCP:LISTEN", "-Fpcn"))?.let(::lsofListeners)
}

/** What [command] prints, when it ends well and soon. */
private suspend fun listing(command: ProcessBuilder): String? = coroutineScope {
  val process = command.redirectError(ProcessBuilder.Redirect.DISCARD).start()
  try {
    val limit = 1_048_576
    val output = async(Dispatchers.IO) { process.inputStream.use { it.readNBytes(limit + 1) } }
    if (!process.waitFor(2, TimeUnit.SECONDS) || process.exitValue() != 0) return@coroutineScope null
    val bytes = output.await()
    if (bytes.size > limit) null else bytes.toString(Charsets.UTF_8)
  }
  finally {
    if (process.isAlive) process.destroyForcibly()
  }
}

private suspend fun scan(roots: List<PreviewRoot>): List<FoundServer>? {
  val before = processTree(roots)
  val listeners = listeners() ?: return null
  val after = processTree(roots)
  return identify(listeners, before, after, ProcessHandle.current().pid())
}

internal fun identify(listeners: List<Listener>, before: ProcessTree, after: ProcessTree, self: Long): List<FoundServer> {
  return listeners.mapNotNull { listener ->
    val pid = listener.pid
    if (pid == self) return@mapNotNull null
    if (pid !in before.started && pid !in after.started) return@mapNotNull FoundServer(listener, null)
    val owner = before.owners[pid] ?: return@mapNotNull null
    if (owner != after.owners[pid] || before.started[pid] == null || before.started[pid] != after.started[pid]) return@mapNotNull null
    FoundServer(listener, owner.threadId, owner.agent)
  }
}

internal data class PreviewScan(val servers: List<FoundServer> = emptyList(), val stale: Boolean = false, val revision: Long = 0)

internal suspend fun previewLoop(
  requested: Channel<Unit>, latest: MutableStateFlow<PreviewScan>, enabled: () -> Boolean,
  roots: () -> List<PreviewRoot>, working: (String) -> Boolean, list: suspend (List<PreviewRoot>) -> List<FoundServer>?,
) {
  while (currentCoroutineContext().isActive) {
    val manual = withTimeoutOrNull(3000) { requested.receive() } != null
    val previous = latest.value
    val owners = if (manual || enabled()) roots() else emptyList()
    if (!manual && owners.none { !it.agent || working(it.threadId) }) {
      if (previous.servers.isNotEmpty() && !previous.stale) latest.value = previous.copy(stale = true)
      continue
    }
    val result = try { list(owners) }
    catch (_: IOException) { null }
    catch (_: SecurityException) { null }
    val retained = previous.servers.filter { server -> server.threadId == null || owners.any { it.threadId == server.threadId } }
    latest.value = PreviewScan(result ?: retained, result == null, previous.revision + 1)
  }
}

@Service(Service.Level.APP)
internal class PreviewServers(scope: CoroutineScope) {
  private val requested = Channel<Unit>(Channel.CONFLATED)
  private val latest = MutableStateFlow(PreviewScan())
  val found = latest.asStateFlow()
  private val hidden = MutableStateFlow(emptySet<Pair<String, String>>())
  val dismissed = hidden.asStateFlow()

  fun hide(threadId: String, url: String) {
    hidden.value += threadId to url
  }

  fun scanNow() {
    requested.trySend(Unit)
  }

  init {
    scope.launch(Dispatchers.IO) {
      val sessions = ThreadSessions.getInstance()
      previewLoop(requested, latest, ::browserEnabled, roots = {
        PreviewRoots.processes.values.removeIf { sessions.store.get(it.threadId) == null }
        PreviewRoots.processes.values.toList()
      }, working = { sessions.hasPreviewWork(it) }, list = ::scan)
    }
  }

  companion object {
    fun get() = service<PreviewServers>()
  }
}
