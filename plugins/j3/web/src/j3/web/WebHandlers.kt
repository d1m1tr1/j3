package j3.web

import com.intellij.ui.jcef.JBCefClient
import j3.browser.WebEdit
import j3.browser.WebSpot
import org.cef.CefSettings
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.callback.CefBeforeDownloadCallback
import org.cef.callback.CefCallback
import org.cef.callback.CefContextMenuParams
import org.cef.callback.CefContextMenuParams.EditStateFlags
import org.cef.callback.CefDownloadItem
import org.cef.callback.CefDownloadItemCallback
import org.cef.callback.CefJSDialogCallback
import org.cef.callback.CefMediaAccessCallback.MediaPermissionFlags
import org.cef.callback.CefMenuModel
import org.cef.handler.CefContextMenuHandlerAdapter
import org.cef.handler.CefDisplayHandlerAdapter
import org.cef.handler.CefFocusHandlerAdapter
import org.cef.handler.CefDownloadHandlerAdapter
import org.cef.handler.CefJSDialogHandler
import org.cef.handler.CefJSDialogHandlerAdapter
import org.cef.handler.CefLifeSpanHandlerAdapter
import org.cef.handler.CefLoadHandler
import org.cef.handler.CefLoadHandlerAdapter
import org.cef.handler.CefRequestHandlerAdapter
import org.cef.handler.CefResourceHandler
import org.cef.handler.CefResourceRequestHandler
import org.cef.handler.CefResourceRequestHandlerAdapter
import org.cef.misc.BoolRef
import org.cef.misc.StringRef
import org.cef.network.CefRequest
import org.cef.network.CefResponse
import org.cef.network.CefURLRequest
import org.cef.security.CefSSLInfo
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities

internal fun installHandlers(page: ChromiumPage, client: JBCefClient, cef: CefBrowser) {
  client.addLifeSpanHandler(Popups(page), cef)
  client.addRequestHandler(Navigation(page), cef)
  client.addLoadHandler(Loading(page), cef)
  client.addDisplayHandler(Display(page), cef)
  client.addDownloadHandler(Downloads(page), cef)
  client.addJSDialogHandler(ScriptDialogs(), cef)
  client.addContextMenuHandler(PageMenu(page), cef)
  client.addFocusHandler(object : CefFocusHandlerAdapter() {
    // The engine itself gives the focus back to its own part of the window: this comes after that.
    override fun onTakeFocus(browser: CefBrowser, next: Boolean) = page.onEdt { page.events.leaves(next) }
  }, cef)
  client.addDragHandler({ _, data, _ -> data == null || data.isFile }, cef)
  client.addDialogHandler({ _, _, _, _, _, _, _, callback ->
    callback.Cancel()
    page.blocked("File selection is disabled in this browser.")
    true
  }, cef)
  client.addPermissionHandler({ _, frame, address, flags, callback ->
    val permission = when (flags) {
      MediaPermissionFlags.DEVICE_VIDEO_CAPTURE -> "Camera"
      MediaPermissionFlags.DEVICE_AUDIO_CAPTURE -> "Microphone"
      MediaPermissionFlags.DEVICE_AUDIO_CAPTURE or MediaPermissionFlags.DEVICE_VIDEO_CAPTURE -> "Camera and microphone"
      else -> null
    }
    val document = page.document
    val began = page.events.began()
    fun stands() = page.usable() && page.document == document && page.events.stands(began)
    val site = address?.let(::webUri)
    val current = webUri(page.address)
    if (page.events.localHost != null || permission == null || frame?.isMain != true || site?.scheme != "https" || current == null ||
        site.rawAuthority != current.rawAuthority || current.scheme != "https" || !page.usable()) {
      callback.Cancel()
    }
    else {
      SwingUtilities.invokeLater {
        if (!stands()) callback.Cancel()
        else {
          val answered = AtomicBoolean()
          page.events.permission("https://" + site.rawAuthority, permission) { accepted ->
            if (answered.compareAndSet(false, true)) {
              if (accepted && stands()) callback.Continue(flags)
              else callback.Cancel()
            }
          }
        }
      }
    }
    true
  }, cef)
}

private fun ChromiumPage.accepts(url: String): Boolean {
  val uri = webUri(url) ?: return false
  val host = events.localHost ?: return true
  return uri.scheme == "https" && uri.rawAuthority == host
}

/** JCEF gives no gesture for window.open. The tab then decides by who drives the page, at the time of the request. */
private fun ChromiumPage.popup(url: String?, gesture: Boolean?): Boolean {
  if (url == null || !accepts(url)) {
    blocked("Only HTTP and HTTPS links can open a new tab.")
    return true
  }
  val ticket = events.popupTicket(gesture)
  if (ticket == null) blocked("Only your own click can open a new tab here.")
  else onEdt { if (usable()) events.popup(url, ticket) }
  return true
}

private class Popups(private val page: ChromiumPage) : CefLifeSpanHandlerAdapter() {
  override fun onBeforePopup(browser: CefBrowser, frame: CefFrame?, url: String?, name: String?): Boolean = page.popup(url, null)
}

private class Navigation(private val page: ChromiumPage) : CefRequestHandlerAdapter() {
  override fun onBeforeBrowse(browser: CefBrowser, frame: CefFrame, request: CefRequest, gesture: Boolean, redirect: Boolean): Boolean {
    val url = request.url ?: return true
    if (frame.isMain) page.main.tries()
    if (url == "about:blank" && !page.ready && page.address.isEmpty()) return false
    if (!page.usable() || !page.accepts(url)) {
      if (frame.isMain) page.blocked("This address cannot open in the browser.", url)
      return true
    }
    if (!page.events.allowsAddress(url, navigation = true, mainPage = frame.isMain, get = request.method == "GET")) {
      if (frame.isMain) page.blocked("This address is on your computer or local network. Allow the agent to use it first.", url)
      return true
    }
    if (frame.isMain && page.main.begins(url)) page.newDocument()
    return false
  }

  override fun onOpenURLFromTab(browser: CefBrowser, frame: CefFrame?, url: String?, gesture: Boolean): Boolean = page.popup(url, gesture)

  override fun getResourceRequestHandler(
    browser: CefBrowser?, frame: CefFrame?, request: CefRequest, navigation: Boolean, download: Boolean,
    initiator: String?, disableDefaultHandling: BoolRef,
  ): CefResourceRequestHandler {
    if (page.events.localHost != null || localPreviewHost(request.url)) disableDefaultHandling.set(true)
    return Resources(page, page.diagnostics.generation)
  }

  override fun onCertificateError(
    browser: CefBrowser, error: CefLoadHandler.ErrorCode, url: String?, info: CefSSLInfo?, callback: CefCallback,
  ): Boolean {
    callback.cancel()
    if (url != null && page.main.isMain(url)) page.onEdt { page.events.certificateProblem(url) }
    else page.blocked("The site's certificate could not be verified.")
    return true
  }
}

/** A request keeps the generation it started in, even when the response arrives after navigation. */
private class Resources(private val page: ChromiumPage, private val generation: Long) : CefResourceRequestHandlerAdapter() {
  private val reported = AtomicBoolean()
  private val began = page.events.began()

  private fun failure(url: String?, status: Int?, category: String) {
    if (!page.closed && reported.compareAndSet(false, true)) page.diagnostics.resource(generation, url, status, category)
  }

  override fun getResourceHandler(browser: CefBrowser?, frame: CefFrame?, request: CefRequest): CefResourceHandler? =
    if (localPreviewHost(request.url)) LocalPreviewResource(page) { failure(it, 404, "http") } else null

  override fun onBeforeResourceLoad(browser: CefBrowser?, frame: CefFrame?, request: CefRequest): Boolean {
    val url = request.url ?: return true
    val scheme = url.substringBefore(':').lowercase()
    val blocked = if (page.events.localHost != null) !page.accepts(url)
                  else url != "about:blank" && scheme !in setOf("http", "https", "ws", "wss", "blob", "data") ||
                       scheme in setOf("http", "https", "ws", "wss") && !page.events.allowsAddress(webAddressOf(url), navigation(request), mainPage(request), request.method == "GET")
    if (blocked) failure(url, null, "blocked")
    return blocked
  }

  /** A redirect to an address that the tab cannot load, or of an agent that is gone, goes to an address that never resolves. */
  override fun onResourceRedirect(browser: CefBrowser?, frame: CefFrame?, request: CefRequest, response: CefResponse?, newUrl: StringRef) {
    val target = newUrl.get() ?: return
    val scheme = target.substringBefore(':').lowercase()
    if (page.events.localHost == null && scheme in setOf("http", "https", "ws", "wss") &&
        (!page.events.stands(began) ||
         !page.events.allowsRedirect(request.url.orEmpty(), webAddressOf(target), navigation(request), mainPage(request), request.method == "GET"))) {
      failure(target, null, "blocked")
      newUrl.set(BLOCKED_ADDRESS)
    }
  }

  override fun onResourceResponse(browser: CefBrowser?, frame: CefFrame?, request: CefRequest, response: CefResponse): Boolean {
    val code = response.status
    if (code in 400..599) failure(request.url, code, "http")
    return false
  }

  override fun onResourceLoadComplete(
    browser: CefBrowser?, frame: CefFrame?, request: CefRequest, response: CefResponse?, status: CefURLRequest.Status?, receivedContentLength: Long,
  ) {
    if (page.closed || reported.get() || generation != page.diagnostics.generation) return
    val code = response?.status
    when {
      code != null && code in 400..599 -> failure(request.url, code, "http")
      response?.error?.name?.contains("CERT") == true -> failure(request.url, null, "certificate")
      status == CefURLRequest.Status.UR_FAILED && response?.error != CefLoadHandler.ErrorCode.ERR_ABORTED ->
        failure(request.url, null, "network")
    }
  }

  override fun onProtocolExecution(browser: CefBrowser?, frame: CefFrame?, request: CefRequest, allowOsExecution: BoolRef) {
    allowOsExecution.set(false)
  }
}

private const val BLOCKED_ADDRESS = "https://blocked.invalid/"

private fun navigation(request: CefRequest): Boolean =
  request.resourceType == CefRequest.ResourceType.RT_MAIN_FRAME || request.resourceType == CefRequest.ResourceType.RT_SUB_FRAME

private fun mainPage(request: CefRequest): Boolean = request.resourceType == CefRequest.ResourceType.RT_MAIN_FRAME

/** A WebSocket address has the same host rules as a web address. */
private fun webAddressOf(url: String): String = when {
  url.startsWith("ws://", ignoreCase = true) -> "http://" + url.drop(5)
  url.startsWith("wss://", ignoreCase = true) -> "https://" + url.drop(6)
  else -> url
}

private class Loading(private val page: ChromiumPage) : CefLoadHandlerAdapter() {
  override fun onLoadingStateChange(browser: CefBrowser, loading: Boolean, back: Boolean, forward: Boolean) {
    page.loading = page.main.runs(loading)
    page.canBack = back
    page.canForward = forward
    if (!loading) page.flushSignIns()
    if (!loading) page.onEdt { page.findGround(0) }
    page.changed()
  }

  override fun onLoadStart(browser: CefBrowser, frame: CefFrame, type: CefRequest.TransitionType?) {
    if (!frame.isMain) return
    page.main.commits()
    page.newDocument(committed = true)
  }

  override fun onLoadError(browser: CefBrowser, frame: CefFrame?, error: CefLoadHandler.ErrorCode, text: String?, url: String?) {
    if (frame?.isMain == true && error != CefLoadHandler.ErrorCode.ERR_ABORTED) {
      page.loading = false
      if (url != null && webUri(url) != null) {
        page.main.failed(url)
        page.onEdt { page.events.loadFailed(url) }
      }
      else page.blocked("The page could not load. Check its address and try again.")
    }
  }
}

private class Display(private val page: ChromiumPage) : CefDisplayHandlerAdapter() {
  override fun onConsoleMessage(browser: CefBrowser, level: CefSettings.LogSeverity?, message: String?, source: String?, line: Int): Boolean {
    val generation = page.diagnostics.generation
    if (!page.closed && page.consoleReady &&
        (level == CefSettings.LogSeverity.LOGSEVERITY_ERROR || level == CefSettings.LogSeverity.LOGSEVERITY_FATAL)) {
      page.diagnostics.console(generation, message)
    }
    return false
  }

  override fun onAddressChange(browser: CefBrowser, frame: CefFrame?, url: String?) {
    if (frame?.isMain != true || url == null || webUri(url) == null) return
    page.addressChanged(url)
  }

  override fun onTitleChange(browser: CefBrowser, title: String?) {
    page.title = title.orEmpty().take(256).filterNot(Char::isISOControl)
    page.changed()
  }
}

private class Downloads(private val page: ChromiumPage) : CefDownloadHandlerAdapter() {
  override fun onBeforeDownload(browser: CefBrowser, item: CefDownloadItem, suggestedName: String?, callback: CefBeforeDownloadCallback): Boolean {
    if (page.events.localHost != null) return true
    val url = item.url ?: return true
    val name = suggestedName.orEmpty().take(140).filter { it.isLetterOrDigit() || it in " .-_" }.trim(' ', '.').ifEmpty { "download" }
    val document = page.document
    val began = page.events.began()
    fun stands() = page.usable() && document == page.document && page.events.stands(began)
    if (webUri(url) != null) page.onEdt {
      if (stands()) {
        val answered = AtomicBoolean()
        // With a place of j3's: the engine's own question for one is a file window, and none of those opens for a page.
        page.events.download(url, name) { place ->
          if (answered.compareAndSet(false, true) && place != null && stands()) callback.Continue(place.toString(), false)
        }
      }
    }
    // JCEF cancels if Continue is not called. Never delegate an unapproved download to Chromium.
    return true
  }

  override fun onDownloadUpdated(browser: CefBrowser, item: CefDownloadItem, callback: CefDownloadItemCallback) {
    if (page.closed && item.isInProgress) callback.cancel()
  }
}

/** The engine's own menu stays empty: j3 draws one. What is under the pointer is read here; the engine takes [CefContextMenuParams] back after it. */
private class PageMenu(private val page: ChromiumPage) : CefContextMenuHandlerAdapter() {
  override fun onBeforeContextMenu(browser: CefBrowser, frame: CefFrame?, params: CefContextMenuParams, model: CefMenuModel) {
    model.clear()
    val flags = params.editStateFlags
    val can = buildSet {
      if (flags and EditStateFlags.CM_EDITFLAG_CAN_CUT != 0) add(WebEdit.CUT)
      if (flags and EditStateFlags.CM_EDITFLAG_CAN_COPY != 0) add(WebEdit.COPY)
      if (flags and EditStateFlags.CM_EDITFLAG_CAN_PASTE != 0) add(WebEdit.PASTE)
      if (flags and EditStateFlags.CM_EDITFLAG_CAN_SELECT_ALL != 0) add(WebEdit.SELECT_ALL)
    }
    fun web(url: String?) = url?.takeIf { webUri(it) != null }
    val picture = params.mediaType == CefContextMenuParams.MediaType.CM_MEDIATYPE_IMAGE
    page.rightClick(frame?.identifier ?: return, params.sourceUrl.orEmpty()) { id, document ->
      WebSpot(params.xCoord, params.yCoord, web(params.linkUrl), if (picture) web(params.sourceUrl) else null, picture && params.hasImageContents(),
              params.selectionText.orEmpty().take(j3.sessions.QUOTE_MAX_CHARS + 2), params.isEditable, can, document, id)
    }
  }
}

private class ScriptDialogs : CefJSDialogHandlerAdapter() {
  override fun onJSDialog(
    browser: CefBrowser, origin: String?, type: CefJSDialogHandler.JSDialogType?, message: String?, defaultPrompt: String?,
    callback: CefJSDialogCallback, suppress: BoolRef,
  ): Boolean {
    suppress.set(true)
    return false
  }

  override fun onBeforeUnloadDialog(browser: CefBrowser, text: String?, reload: Boolean, callback: CefJSDialogCallback): Boolean {
    callback.Continue(true, "")
    return true
  }
}
