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
  return "https://www.google.com/search?q=" + URLEncoder.encode(value, Charsets.UTF_8)
}

internal fun browserSite(address: String): String? = browserUrl(address)?.let { URI(it).rawAuthority }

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
