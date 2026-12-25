package j3.agents

import com.intellij.openapi.application.ApplicationManager
import com.intellij.util.net.JdkProxyProvider
import com.intellij.util.net.ProxyAuthentication
import com.intellij.util.net.ssl.CertificateManager
import java.io.IOException
import java.net.Authenticator
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.security.cert.X509Certificate

/** The proxies of j3's settings; those of the Java runtime where there is no app. */
internal fun settingsProxy(): ProxySelector =
  if (ApplicationManager.getApplication() == null) ProxySelector.getDefault() ?: HttpDirect else JdkProxyProvider.getInstance().proxySelector

/** What answers a proxy of j3's settings that asks for a name and a password. */
internal fun settingsProxyLogin(): Authenticator? = if (ApplicationManager.getApplication() == null) null else JdkProxyProvider.getInstance().authenticator

/** Trusts what the system trusts and what the user accepted in j3; null where there is no app: the runtime's own. */
internal fun trustedContext(): javax.net.ssl.SSLContext? = if (ApplicationManager.getApplication() == null) null else CertificateManager.getInstance().sslContext

/** The certificates that the user accepted in j3. */
private fun acceptedCertificates(): List<X509Certificate> =
  if (ApplicationManager.getApplication() == null) emptyList() else CertificateManager.getInstance().customTrustManager.certificates

/** The name and the password for a proxy that j3 knows already: nobody is asked for them. */
private fun knownLogin(host: String, port: Int): Pair<String, String>? {
  if (ApplicationManager.getApplication() == null) return null
  val known = ProxyAuthentication.getInstance().getKnownAuthentication(host, port) ?: return null
  return (known.userName ?: return null) to known.getPasswordAsString().orEmpty()
}

/** Where npm goes as a rule: the proxy of j3's settings is asked for this address. */
private val NPM_PLACE = URI("https://registry.npmjs.org/")

/**
 * [env] for npm: with the proxy of j3's settings, when they name one, else that of the environment as it is, and with
 * the certificates that the system trusts and those that were [accepted] in j3, in a file in [folder]. A setting of the
 * user's npm still counts before them, and a variable of the user's for certificates stays.
 */
internal fun npmEnvironment(
  env: Map<String, String>, folder: Path, settings: ProxySelector = settingsProxy(), login: (host: String, port: Int) -> Pair<String, String>? = ::knownLogin,
  accepted: () -> List<X509Certificate> = ::acceptedCertificates,
): Map<String, String> {
  val out = HashMap(env)
  val proxy = settings.select(NPM_PLACE).orEmpty().firstOrNull { it.type() == Proxy.Type.HTTP }?.address() as? InetSocketAddress
  if (proxy != null) {
    fun coded(text: String) = java.net.URLEncoder.encode(text, Charsets.UTF_8).replace("+", "%20")
    val who = login(proxy.hostString, proxy.port)?.let { (name, password) -> "${coded(name)}:${coded(password)}@" }.orEmpty()
    for (name in listOf("HTTPS_PROXY", "HTTP_PROXY")) for (each in listOf(name, name.lowercase())) out[each] = "http://$who${proxy.hostString}:${proxy.port}"
  }
  // An older Node.js knows no such variable, and passes it over.
  out.putIfAbsent("NODE_USE_SYSTEM_CA", "1")
  val certificates = if ("NODE_EXTRA_CA_CERTS" in env) emptyList() else accepted()
  if (certificates.isNotEmpty()) {
    val coder = java.util.Base64.getMimeEncoder(64, "\n".toByteArray())
    val text = certificates.joinToString("") { "-----BEGIN CERTIFICATE-----\n${coder.encodeToString(it.encoded)}\n-----END CERTIFICATE-----\n" }
    out["NODE_EXTRA_CA_CERTS"] = Files.writeString(folder.resolve("certificates.pem"), text).toString()
  }
  return out
}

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
