package j3.web

import j3.browser.WebResource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.launch
import org.cef.callback.CefCallback
import org.cef.handler.CefResourceHandlerAdapter
import org.cef.misc.IntRef
import org.cef.misc.StringRef
import org.cef.network.CefRequest
import org.cef.network.CefResponse
import java.util.concurrent.atomic.AtomicBoolean

/** Reserve the whole suffix, even for a URL too long or otherwise invalid for [webUri]. CEF supplies a canonical URL. */
internal fun localPreviewHost(url: String?): Boolean {
  val authority = url?.substringAfter("://", "")?.takeWhile { it != '/' && it != '?' && it != '#' } ?: return false
  val host = authority.substringAfterLast('@').substringBefore(':').trimEnd('.')
  return host.endsWith(".j3-local.invalid", ignoreCase = true) || host.equals("j3-local.invalid", ignoreCase = true)
}

// Keep the permit until CEF consumes the bytes. Also bound abandoned requests.
private val deliveries = Semaphore(4)

// JCEF has no charset setter. Give Chromium the encoding of HTML without a byte order mark.
private val utf8 = "\uFEFF".toByteArray()

private fun WebResource.forChromium(): WebResource {
  if (mime != "text/html" || bytes.isEmpty() || bytes.take(3) == utf8.toList()) return this
  if (bytes.size >= 2 && (bytes[0] == (-1).toByte() && bytes[1] == (-2).toByte() ||
                          bytes[0] == (-2).toByte() && bytes[1] == (-1).toByte())) return this
  return WebResource(utf8 + bytes, mime)
}

private const val LOCAL_POLICY =
  "default-src 'self'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; " +
  "img-src 'self' data: blob:; media-src 'self' data: blob:; font-src 'self' data:; connect-src 'self'; " +
  "worker-src 'none'; object-src 'none'; frame-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'"

/** One request. Only the owning tab can resolve a resource, and no failure delegates to the network. */
internal class LocalPreviewResource(private val page: ChromiumPage, private val missing: (String?) -> Unit) : CefResourceHandlerAdapter() {
  private val scope = CoroutineScope(Dispatchers.IO)
  private val pending = AtomicBoolean(true)
  @Volatile private var resource: WebResource? = null
  private var offset = 0

  override fun processRequest(request: CefRequest, callback: CefCallback): Boolean {
    // Never take a native request object to the worker. The tab checks its exact origin and the root on every read.
    val url = request.url
    val get = request.method == "GET"
    scope.launch {
      deliveries.withPermit {
        try {
          respond(url, get, callback)
          if (resource != null) delay(60_000)
        }
        finally { resource = null }
      }
    }
    return true
  }

  private fun respond(url: String?, get: Boolean, callback: CefCallback) {
    val uri = url?.let(::webUri)
    val file = if (get && uri != null && uri.scheme == "https" && uri.port == -1 && page.usable()) {
      page.events.localResource(url)?.forChromium()
    }
    else null
    if (!pending.compareAndSet(true, false)) return
    if (!scope.isActive || !page.usable()) callback.cancel()
    else {
      if (file == null) missing(url)
      resource = file
      callback.Continue()
    }
  }

  override fun getResponseHeaders(response: CefResponse, responseLength: IntRef, redirectUrl: StringRef?) {
    val file = resource
    response.status = if (file == null) 404 else 200
    response.statusText = if (file == null) "Not Found" else "OK"
    response.mimeType = file?.mime ?: "text/plain"
    if (file?.mime?.startsWith("text/") == true) response.setHeaderByName("Content-Type", "${file.mime}; charset=utf-8", true)
    response.setHeaderByName("X-DNS-Prefetch-Control", "off", true)
    response.setHeaderByName("Cache-Control", "no-store", true)
    response.setHeaderByName("X-Content-Type-Options", "nosniff", true)
    response.setHeaderByName("Referrer-Policy", "no-referrer", true)
    response.setHeaderByName("Cross-Origin-Resource-Policy", "same-origin", true)
    response.setHeaderByName("Content-Security-Policy", LOCAL_POLICY, true)
    responseLength.set(file?.bytes?.size ?: 0)
    if (file == null || file.bytes.isEmpty()) cancel()
  }

  override fun readResponse(dataOut: ByteArray, bytesToRead: Int, bytesRead: IntRef, callback: CefCallback): Boolean {
    bytesRead.set(0)
    val bytes = resource?.bytes ?: return false
    if (!scope.isActive || page.closed) {
      cancel()
      return false
    }
    val count = minOf(bytesToRead, dataOut.size, bytes.size - offset)
    if (count <= 0) return false
    bytes.copyInto(dataOut, 0, offset, offset + count)
    offset += count
    bytesRead.set(count)
    if (offset == bytes.size) cancel()
    return true
  }

  override fun cancel() {
    pending.set(false)
    scope.cancel()
    resource = null
  }
}
