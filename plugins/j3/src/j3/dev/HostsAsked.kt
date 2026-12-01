package j3.dev

import com.intellij.openapi.application.ApplicationManager
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger

private val PROXY_LINE = Regex("^ProxySelector Request for (\\S+)")
private val HOST_HEADER = Regex("\\{Host: ([^}\\s]{1,253})\\}")

/**
 * The host a line of the JDK's HTTP connection names: the address the proxy selector is asked about, or the `Host`
 * header of a request. Null for any other line. Only the name is taken; the rest of the line is not kept.
 */
internal fun hostOf(message: String): String? {
  PROXY_LINE.find(message)?.let { found ->
    return runCatching { java.net.URI(found.groupValues[1]).host }.getOrNull()?.takeIf { it.isNotEmpty() }
  }
  val header = HOST_HEADER.find(message)?.groupValues?.get(1) ?: return null
  return header.substringBefore(':').takeIf { it.isNotEmpty() }
}

/**
 * Dev home only: the hosts this process asked over HTTP or HTTPS since j3 started, as the JDK's own connection
 * (`HttpURLConnection`, which the platform's requests go through) names them in its log. Each line is read for the
 * host and dropped; nothing is written to the app's log. It sees nothing that was asked before it was installed,
 * nor a connection made by another HTTP client.
 */
internal object HostsAsked {
  private const val LOGGER = "sun.net.www.protocol.http.HttpURLConnection"
  private val hosts = ConcurrentHashMap.newKeySet<String>()
  /** How many lines named a host: a host asked again is counted again. */
  private val lines = java.util.concurrent.atomic.AtomicInteger()
  /** By host, the classes of the platform that asked first: names of classes only, to find who asks. */
  private val askers = ConcurrentHashMap<String, String>()
  // Held: the log keeps its loggers only while someone does.
  private var logger: Logger? = null

  private val handler = object : Handler() {
    override fun publish(record: LogRecord) {
      val message = record.message ?: return
      val host = hostOf(message)?.lowercase() ?: return
      lines.incrementAndGet()
      hosts += host
      askers.computeIfAbsent(host) {
        Throwable().stackTrace.asSequence().map { it.className }
          .filter { it.startsWith("com.intellij.") && !it.startsWith("com.intellij.util.io.HttpRequests") && !it.startsWith("com.intellij.util.io.") }
          .map { it.substringAfterLast('.') }.distinct().take(12).joinToString(">")
      }
    }

    override fun flush() {}

    override fun close() {}
  }

  @Synchronized
  fun install(): Boolean {
    if (logger != null) return false
    val made = Logger.getLogger(LOGGER)
    made.useParentHandlers = false
    made.level = Level.FINEST
    made.addHandler(handler)
    logger = made
    return true
  }

  val installed: Boolean get() = logger != null

  fun asked(): List<String> = hosts.sorted()

  /** How many times a host was named since [install]. */
  fun count(): Int = lines.get()

  /** Who asked each host first, by class names. */
  fun askers(): Map<String, String> = askers.toSortedMap()
}

/** Puts [HostsAsked] in place as the app starts, in an internal build running on the dev home only. */
internal class HostsAskedStarter : com.intellij.ide.ApplicationInitializedListener {
  override suspend fun execute() {
    if (!ApplicationManager.getApplication().isInternal) return
    if (devHomeProblem(System.getProperty("j3.home"), System.getProperty("user.home")) != null) return
    HostsAsked.install()
  }
}
