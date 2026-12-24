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
import java.nio.file.attribute.BasicFileAttributes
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

/** Each tab has a separate origin. Only stylesheets can come from elsewhere in the checkout. */
internal class LocalHtml private constructor(
  val file: Path,
  val folder: String,
  private val root: Path,
  private val rootKey: Any,
  private val parentKey: Any,
  private val pagePath: List<String>,
  /** Expected `artifactStamp.revision` for the FIRST load of an offered file; cleared after that load matches. */
  @Volatile private var firstLoadStamp: String? = null,
) {
  val host = UUID.randomUUID().toString() + ".j3-local.invalid"
  val url: String = URI("https", host, pagePath.joinToString("/", prefix = "/"), null).toASCIIString()
  private val directory = pagePath.dropLast(1)

  companion object {
    /** The caller has resolved the file under the thread folder. Check the page size before replacing the editor. */
    fun from(path: Path, folder: String = path.parent.toString(), expectedStamp: String? = null): LocalHtml? {
      val file = jdkFileSystem().getPath(path.toString())
      if (!file.isAbsolute || !isHtmlPath(file.toString()) || file.fileName.toString().any { it == '\\' || it.isISOControl() }) return null
      return try {
        val parent = Files.readAttributes(file.parent, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (!parent.isDirectory || !Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) > MAX_BYTES) return null
        val checkout = file.fileSystem.getPath(folder).toRealPath()
        val directory = file.parent.toRealPath()
        if (!directory.startsWith(checkout)) return null
        val relative = checkout.relativize(directory.resolve(file.fileName)).map { it.toString() }
        // Keep a private or deeply nested page accessible without exposing hidden directories.
        val isolated = relative.size > 40 || relative.dropLast(1).any { it.startsWith('.') || '\\' in it || it.any(Char::isISOControl) }
        val root = if (isolated) directory else checkout
        val parts = if (isolated) listOf(file.fileName.toString()) else relative
        val rootKey = Files.readAttributes(root, BasicFileAttributes::class.java, NOFOLLOW_LINKS).fileKey() ?: return null
        if (expectedStamp != null && j3.talk.artifactStamp(file.fileSystem.getPath(folder).normalize(), file)?.revision != expectedStamp) return null
        LocalHtml(file, folder, root, rootKey, parent.fileKey() ?: return null, parts, expectedStamp).takeIf { it.url.length <= 8192 }
      }
      catch (_: IOException) { null }
      catch (_: SecurityException) { null }
    }
  }

  /** The file that the page at [path] of this origin is from, by the folder that the user knows; the first page for a path that leaves it. */
  fun fileAt(path: String): Path {
    val top = pagePath.fold(file) { at, _ -> at.parent }
    val named = try { top.resolve(path).normalize() } catch (_: java.nio.file.InvalidPathException) { return file }
    return if (named.startsWith(top) && named != top) named else file
  }

  /** Called on IO. Resolve each component relative to the open directory, without following links. */
  fun read(address: String): WebResource? {
    val uri = try { URI(address) } catch (_: URISyntaxException) { return null }
    if (uri.scheme != "https" || uri.rawAuthority != host || !uri.rawPath.startsWith('/')) return null
    val parts = uri.path.drop(1).split('/')
    if (parts.size > 40 || parts.any { it.isEmpty() || it == "." || it == ".." || '\\' in it || it.any(Char::isISOControl) }) return null
    if (parts.any { it.startsWith('.') } && parts != pagePath) return null
    val mime = assetTypes[parts.last().substringAfterLast('.', "").lowercase()] ?: return null
    val inPageFolder = parts.size > directory.size && parts.take(directory.size) == directory
    if (!inPageFolder && mime != "text/css") return null
    return try {
      Files.newDirectoryStream(root).use { dir ->
        if (dir !is SecureDirectoryStream<Path>) return null
        if (dir.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes().fileKey() != rootKey) return null
        val pin = if (parts == pagePath) firstLoadStamp else null
        if (pin != null) {
          val nowStamp = j3.talk.artifactStamp(file.fileSystem.getPath(folder).normalize(), file)?.revision
          if (nowStamp != pin) return null
        }
        val bytes = load(dir, parts, 0, inPageFolder) ?: return null
        if (pin != null) {
          val afterStamp = j3.talk.artifactStamp(file.fileSystem.getPath(folder).normalize(), file)?.revision
          if (afterStamp != pin) return null
          firstLoadStamp = null
        }
        WebResource(bytes, mime)
      }
    }
    catch (_: IOException) { null }
    catch (_: SecurityException) { null }
  }

  private fun load(dir: SecureDirectoryStream<Path>, parts: List<String>, index: Int, inPageFolder: Boolean): ByteArray? {
    if (inPageFolder && index == directory.size &&
        dir.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes().fileKey() != parentKey) return null
    val name = file.fileSystem.getPath(parts[index])
    if (index < parts.lastIndex) return dir.newDirectoryStream(name, NOFOLLOW_LINKS).use { load(it, parts, index + 1, inPageFolder) }
    val attr = dir.getFileAttributeView(name, BasicFileAttributeView::class.java, NOFOLLOW_LINKS).readAttributes()
    if (!attr.isRegularFile || attr.size() > MAX_BYTES) return null
    return dir.newByteChannel(name, setOf(READ, NOFOLLOW_LINKS)).use {
      Channels.newInputStream(it).readNBytes(MAX_BYTES + 1).takeIf { bytes -> bytes.size <= MAX_BYTES }
    }
  }
}
