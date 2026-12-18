package j3.ui.web

import j3.browser.WebResource
import j3.checkpoints.jdkFileSystem
import j3.threads.J3Thread
import j3.threads.isHtmlPath
import j3.ui.files.Owner
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.nio.channels.Channels
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributeView
import java.util.UUID

internal fun renderHtml(path: String, enabled: Boolean, thread: String?, source: Boolean, line: Int?, locating: Boolean): Boolean =
  enabled && !thread.isNullOrBlank() && !source && line == null && !locating && isHtmlPath(path)

/** A project row can outlive the switch to a thread. Only use the selection for the same checkout. */
internal fun htmlThread(owner: Owner, selected: J3Thread?): String? =
  owner.threadId ?: selected?.takeIf { it.projectPath == owner.project && it.workDir == owner.folder }?.id

internal fun localHtmlHost(host: String): Boolean = host.trimEnd('.').endsWith(".j3-local.invalid", ignoreCase = true)

private val assetTypes = mapOf(
  "html" to "text/html", "htm" to "text/html", "css" to "text/css", "js" to "text/javascript", "mjs" to "text/javascript",
  "svg" to "image/svg+xml", "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "gif" to "image/gif",
  "webp" to "image/webp", "avif" to "image/avif", "ico" to "image/x-icon", "woff" to "font/woff", "woff2" to "font/woff2",
  "ttf" to "font/ttf", "otf" to "font/otf", "wasm" to "application/wasm",
)
private const val MAX_BYTES = 32 * 1024 * 1024

/** One virtual origin per tab. The browser cannot resolve a file URL or browse the parent directory. */
internal class LocalHtml private constructor(val file: Path, val folder: String, private val key: Any) {
  val host = UUID.randomUUID().toString() + ".j3-local.invalid"
  val url: String = URI("https", host, "/" + file.fileName, null).toASCIIString()

  companion object {
    /** The caller has resolved the file under the thread folder. Check the page size before replacing the editor. */
    fun from(path: Path, folder: String = path.parent.toString()): LocalHtml? {
      val file = jdkFileSystem().getPath(path.toString())
      if (!file.isAbsolute || !isHtmlPath(file.toString()) || file.fileName.toString().any { it == '\\' || it.isISOControl() }) return null
      return try {
        val parent = Files.readAttributes(file.parent, java.nio.file.attribute.BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (!parent.isDirectory || !Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) > MAX_BYTES) return null
        if (!file.parent.toRealPath().startsWith(file.fileSystem.getPath(folder).toRealPath())) return null
        LocalHtml(file, folder, parent.fileKey() ?: return null).takeIf { it.url.length <= 8192 }
      }
      catch (_: IOException) { null }
      catch (_: SecurityException) { null }
    }
  }

  /** Called on IO. Resolve each component relative to the open directory, without following links. */
  fun read(address: String): WebResource? {
    val uri = try { URI(address) } catch (_: URISyntaxException) { return null }
    if (uri.scheme != "https" || uri.rawAuthority != host || !uri.rawPath.startsWith('/')) return null
    val parts = uri.path.drop(1).split('/')
    if (parts.size > 40 || parts.any { it.isEmpty() || it == "." || it == ".." || '\\' in it || it.any(Char::isISOControl) }) return null
    if (parts.any { it.startsWith('.') } && parts.singleOrNull() != file.fileName.toString()) return null
    val mime = assetTypes[parts.last().substringAfterLast('.', "").lowercase()] ?: return null
    return try {
      Files.newDirectoryStream(file.parent).use { dir ->
        if (dir !is SecureDirectoryStream<Path>) return null
        if (dir.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes().fileKey() != key) return null
        val bytes = load(dir, parts, 0) ?: return null
        WebResource(bytes, mime)
      }
    }
    catch (_: IOException) { null }
    catch (_: SecurityException) { null }
  }

  private fun load(dir: SecureDirectoryStream<Path>, parts: List<String>, index: Int): ByteArray? {
    val name = file.fileSystem.getPath(parts[index])
    if (index < parts.lastIndex) return dir.newDirectoryStream(name, NOFOLLOW_LINKS).use { load(it, parts, index + 1) }
    val attr = dir.getFileAttributeView(name, BasicFileAttributeView::class.java, NOFOLLOW_LINKS).readAttributes()
    if (!attr.isRegularFile || attr.size() > MAX_BYTES) return null
    return dir.newByteChannel(name, setOf(READ, NOFOLLOW_LINKS)).use {
      Channels.newInputStream(it).readNBytes(MAX_BYTES + 1).takeIf { bytes -> bytes.size <= MAX_BYTES }
    }
  }
}
