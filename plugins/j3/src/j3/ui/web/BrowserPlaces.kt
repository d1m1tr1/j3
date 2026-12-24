package j3.ui.web

import j3.ownerOnly
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.WRITE

private fun unsafe(text: String) = text.any { it.isISOControl() || it == '\\' || Character.getType(it) == Character.FORMAT.toInt() }

/** Only an absolute web address can cross the boundary to either browser. */
internal fun browserUrl(text: String): String? {
  if (text.length !in 1..65_536 || unsafe(text)) return null
  val uri = try { URI(text) } catch (_: URISyntaxException) { return null }
  if (uri.scheme?.lowercase() !in listOf("http", "https") || uri.host.isNullOrBlank() || uri.rawUserInfo != null) return null
  if (uri.rawAuthority.endsWith(':') || uri.port != -1 && uri.port !in 1..65535) return null
  return uri.toASCIIString()
}

/** Search only after the user presses Enter. A broken address or a local file is never a search. */
internal fun browserAddress(text: String): String? {
  if (unsafe(text) || text.length > 65_536) return null
  val value = text.trim()
  if (value.isEmpty() || value.startsWith('/') || value.startsWith("~/") || value.startsWith("./") || value.startsWith("../")) return null
  browserUrl(value)?.let { return it }
  val site = value.substringBefore('/').substringBefore('?').substringBefore('#')
  if ('@' in site || "://" in value) return null
  val host = if (site.startsWith('[')) site.substringBefore(']') + "]" else site.substringBefore(':')
  val local = host.equals("localhost", true) || host.endsWith(".localhost", true) || host.startsWith("127.") || host == "[::1]"
  if (local || ('.' in host || host.startsWith('[')) && !value.any(Char::isWhitespace)) {
    return browserUrl((if (local) "http://" else "https://") + value)
  }
  if (':' in site || value.contains('/') || value.contains('=') || value.contains('@')) return null
  return browserSearch(value)
}

/** The address of a search for [words], also when they look like an address. */
internal fun browserSearch(words: String): String =
  "https://www.google.com/search?q=" + URLEncoder.encode(oneLine(words).take(SEARCH_CHARS).dropLastWhile(Char::isHighSurrogate), Charsets.UTF_8)

/** The most of a selection that is searched for: written for an address it still fits in one. */
private const val SEARCH_CHARS = 800

internal fun browserSite(address: String): String? = browserUrl(address)?.let { URI(it).rawAuthority }

/** The scheme, the host and the port of [address] in lower case, without a default port, and an IPv6 number as the engine writes it. An agent gets access per origin. */
internal fun browserOrigin(address: String): String? {
  val uri = URI(browserUrl(address) ?: return null)
  val scheme = uri.scheme.lowercase()
  val host = uri.host?.lowercase()?.removeSuffix(".")?.let { if (it.startsWith('[')) shortIpv6(it) else it } ?: return null
  val port = uri.port.takeUnless { it == -1 || scheme == "http" && it == 80 || scheme == "https" && it == 443 }
  return "$scheme://$host" + (port?.let { ":$it" } ?: "")
}

/** [bracketed] with its longest run of zeros written `::`; as it is when it is no number. */
private fun shortIpv6(bracketed: String): String {
  if ('%' in bracketed) return bracketed
  val read = try { java.net.InetAddress.getByName(bracketed).address } catch (_: java.net.UnknownHostException) { return bracketed }
  // Java gives an IPv4 number in an IPv6 one as four bytes.
  val bytes = if (read.size == 4) ByteArray(10) + byteArrayOf(-1, -1) + read else read
  val groups = (0 until 8).map { (bytes[2 * it].toInt() and 0xff shl 8) or (bytes[2 * it + 1].toInt() and 0xff) }
  fun zeros(from: Int) = groups.drop(from).takeWhile { it == 0 }.size
  val start = (0 until 8).maxBy(::zeros)
  val words = groups.map { it.toString(16) }
  if (zeros(start) < 2) return words.joinToString(":", "[", "]")
  return "[" + words.take(start).joinToString(":") + "::" + words.drop(start + zeros(start)).joinToString(":") + "]"
}

private fun browserHost(address: String): String? {
  val host = browserUrl(address)?.let { URI(it).host } ?: return null
  if (host.startsWith('[')) return host.lowercase()
  val ascii = try { java.net.IDN.toASCII(host, java.net.IDN.ALLOW_UNASSIGNED) } catch (_: IllegalArgumentException) { return null }
  return ascii.lowercase().removeSuffix(".").takeIf { it.isNotEmpty() && ascii.all { c -> c.code < 128 } }
}

/** A loopback host. Only the user can open a preview server on one of them. */
internal fun loopbackAddress(address: String): Boolean = browserHost(address)?.let(::loopbackName) == true

private val localSuffixes = listOf(".localhost", ".local", ".internal", ".lan", ".home.arpa", ".localdomain", ".intranet", ".corp")

/**
 * True for a loopback, private, link-local, shared or reserved address, and for a name that only a local network can know.
 * An address that this function cannot read is also private. A public name that resolves to a private address is not found.
 */
internal fun privateAddress(address: String): Boolean {
  val host = browserHost(address) ?: return true
  if (host.startsWith('[')) return privateIp(host) != false
  if (host == "localhost" || localSuffixes.any(host::endsWith) || '.' !in host) return true
  val last = host.substringAfterLast('.')
  if (last.all(Char::isDigit) || last.startsWith("0x")) return ipv4(host)?.let(::privateV4) ?: true
  return false
}

/** The WHATWG IPv4 parser: each part is decimal, octal with a leading 0, or hexadecimal with 0x. */
private fun ipv4(host: String): Long? {
  val parts = host.split('.')
  if (parts.size > 4) return null
  val numbers = parts.map { part ->
    val (digits, radix) = when {
      part.startsWith("0x") -> part.drop(2) to 16
      part.length > 1 && part.startsWith('0') -> part.drop(1) to 8
      else -> part to 10
    }
    if (part.isEmpty() || digits.length > 12) return null
    if (digits.isEmpty()) 0L else digits.toLongOrNull(radix) ?: return null
  }
  if (numbers.dropLast(1).any { it > 255 } || numbers.last() >= 1L shl (8 * (5 - numbers.size))) return null
  var value = numbers.last()
  for ((index, number) in numbers.dropLast(1).withIndex()) value += number shl (8 * (3 - index))
  return value
}

private fun privateV4(value: Long): Boolean {
  fun within(base: String, bits: Int): Boolean {
    val start = ipv4(base) ?: return false
    return value shr (32 - bits) == start shr (32 - bits)
  }
  return within("0.0.0.0", 8) || within("10.0.0.0", 8) || within("100.64.0.0", 10) || within("127.0.0.0", 8) ||
         within("169.254.0.0", 16) || within("172.16.0.0", 12) || within("192.0.0.0", 24) || within("192.168.0.0", 16) ||
         within("198.18.0.0", 15) || within("224.0.0.0", 3)
}

/** Null if [bracketed] is no IPv6 literal. A literal never goes to DNS. */
private fun privateIp(bracketed: String): Boolean? {
  if ('%' in bracketed) return true
  val ip = try { java.net.InetAddress.getByName(bracketed) } catch (_: java.net.UnknownHostException) { return null }
  val bytes = ip.address
  fun v4(from: Int) = privateV4(bytes.copyOfRange(from, from + 4).fold(0L) { sum, b -> (sum shl 8) or (b.toLong() and 0xff) })
  if (bytes.size == 4) return v4(0)
  val nat64 = bytes[0] == 0.toByte() && bytes[1] == 0x64.toByte() && bytes[2] == 0xff.toByte() && bytes[3] == 0x9b.toByte() &&
              (4..11).all { bytes[it] == 0.toByte() }
  val compatible = (0..11).all { bytes[it] == 0.toByte() }
  return ip.isAnyLocalAddress || ip.isLoopbackAddress || ip.isLinkLocalAddress || ip.isSiteLocalAddress || ip.isMulticastAddress ||
         (bytes[0].toInt() and 0xfe) == 0xfc || nat64 && v4(12) || compatible && v4(12)
}

internal fun browserTitle(title: String, address: String): String {
  val label = j3.threads.plainLine(title).replace('<', '‹').replace('>', '›').trim().ifEmpty { browserSite(address) ?: "New Tab" }
  return if (label.length <= 64) label else label.take(63).dropLastWhile(Char::isHighSurrogate) + "…"
}

/** Keep no titles, fragment, query or credentials. Long opaque paths and sign-in links keep only the origin. */
internal fun savedAddress(address: String): String? {
  val url = URI(browserUrl(address) ?: return null)
  if (localHtmlHost(url.host)) return null
  val site = url.scheme.lowercase() + "://" + url.rawAuthority.lowercase()
  val path = url.rawPath.orEmpty()
  val safe = path.length <= 512 && path.split('/').all { part ->
    part.length <= 32 && part.all { it.isLetterOrDigit() || it in "._-" } &&
    part.lowercase() !in setOf("reset", "password", "token", "invite", "auth", "oauth", "callback", "secret", "login", "verify")
  }
  return site + if (safe && path.isNotEmpty()) path else "/"
}

internal data class BrowserEntries(val history: List<String> = emptyList(), val bookmarks: List<String> = emptyList())

/** Each edit reads the latest list under the same lock. This file belongs to the user's profile. */
internal class BrowserPlaces(private val home: Path) {
  private companion object {
    val lock = Any()
    const val LIMIT = 1_048_576
  }

  private fun file(): Path = home.toRealPath().resolve("browser-places.txt")

  fun read(): BrowserEntries = synchronized(lock) {
    val file = file()
    if (Files.notExists(file, NOFOLLOW_LINKS)) return@synchronized BrowserEntries()
    if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) throw IOException()
    val bytes = Files.newInputStream(file, NOFOLLOW_LINKS).use { it.readNBytes(LIMIT + 1) }
    if (bytes.size > LIMIT) throw IOException()
    val history = mutableListOf<String>()
    val bookmarks = mutableListOf<String>()
    for (line in bytes.toString(Charsets.UTF_8).lineSequence().filter { it.isNotBlank() }) {
      val value = line.drop(2)
      if (value != savedAddress(value)) throw IOException()
      when {
        line.startsWith("H ") -> history += value
        line.startsWith("B ") -> bookmarks += value
        else -> throw IOException()
      }
    }
    BrowserEntries(history, bookmarks)
  }

  private fun edit(change: (BrowserEntries) -> BrowserEntries) = synchronized(lock) {
    val entries = change(read())
    val text = buildString {
      for (url in entries.history) appendLine("H $url")
      for (url in entries.bookmarks) appendLine("B $url")
    }
    if (text.length > LIMIT) throw IOException()
    val file = file()
    val temp = Files.createTempFile(file.parent, ".browser-", ".tmp", *ownerOnly(file.parent, folder = false))
    try {
      Files.writeString(temp, text, WRITE, NOFOLLOW_LINKS)
      Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING)
    }
    finally {
      Files.deleteIfExists(temp)
    }
    Unit
  }

  fun visit(address: String, privateTab: Boolean) {
    if (privateTab) return
    val url = savedAddress(address) ?: return
    edit { it.copy(history = (listOf(url) + (it.history - url)).take(100)) }
  }

  fun bookmark(address: String, privateTab: Boolean) {
    if (privateTab) return
    val url = savedAddress(address) ?: return
    edit { it.copy(bookmarks = listOf(url) + (it.bookmarks - url)) }
  }

  fun removeBookmark(address: String) = edit { it.copy(bookmarks = it.bookmarks - address) }
  fun clearHistory() = edit { it.copy(history = emptyList()) }
}
