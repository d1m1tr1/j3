package j3.agents

import com.intellij.openapi.application.ApplicationManager
import com.intellij.util.net.JdkProxyProvider
import java.io.IOException
import java.net.Authenticator
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI

/** The proxies of j3's settings; those of the Java runtime where there is no app. */
internal fun settingsProxy(): ProxySelector =
  if (ApplicationManager.getApplication() == null) ProxySelector.getDefault() ?: HttpDirect else JdkProxyProvider.getInstance().proxySelector

/** What answers a proxy of j3's settings that asks for a name and a password. */
internal fun settingsProxyLogin(): Authenticator? = if (ApplicationManager.getApplication() == null) null else JdkProxyProvider.getInstance().authenticator

private object HttpDirect : ProxySelector() {
  override fun select(uri: URI): List<Proxy> = listOf(Proxy.NO_PROXY)
  override fun connectFailed(uri: URI, at: SocketAddress, e: IOException) = Unit
}

/** [settings], and where they name no proxy for an address, the one that [env] names (`HTTPS_PROXY`, `HTTP_PROXY`, `ALL_PROXY`, `NO_PROXY`, in small letters too). */
internal fun withEnvironmentProxy(settings: ProxySelector, env: Map<String, String>): ProxySelector = object : ProxySelector() {
  override fun select(uri: URI): List<Proxy> {
    val set = settings.select(uri).orEmpty()
    if (set.any { it.type() != Proxy.Type.DIRECT }) return set
    return environmentProxy(uri, env)?.let { listOf(Proxy(Proxy.Type.HTTP, it)) } ?: listOf(Proxy.NO_PROXY)
  }

  override fun connectFailed(uri: URI, at: SocketAddress, e: IOException) = settings.connectFailed(uri, at, e)
}

private fun environmentProxy(uri: URI, env: Map<String, String>): InetSocketAddress? {
  fun named(name: String): String? = (env[name] ?: env[name.uppercase()])?.trim()?.takeIf { it.isNotEmpty() }
  val host = uri.host?.lowercase() ?: return null
  val passed = named("no_proxy").orEmpty().split(',', ' ').map { it.trim().lowercase().substringBefore(':').removePrefix("*.").removePrefix(".") }.filter { it.isNotEmpty() }
  if (passed.any { it == "*" || host == it || host.endsWith(".$it") }) return null
  val value = named("${uri.scheme.lowercase()}_proxy") ?: named("all_proxy") ?: return null
  val at = try { URI(if ("://" in value) value else "http://$value") } catch (_: java.net.URISyntaxException) { return null }
  // Java's client speaks to a proxy by plain http alone.
  if (!at.scheme.equals("http", ignoreCase = true) || at.host == null) return null
  return InetSocketAddress(at.host, if (at.port > 0) at.port else 80)
}
