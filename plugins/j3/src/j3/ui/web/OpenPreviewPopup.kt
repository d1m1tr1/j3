package j3.ui.web

import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.Disposer
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.ui.JBUI
import j3.sessions.ThreadSessions
import j3.ui.kit.KitSizes
import j3.ui.kit.KitSpace
import j3.ui.kit.KitColor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.Font
import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import kotlin.coroutines.resume

private suspend fun resolveName(host: String): List<InetAddress> = suspendCancellableCoroutine { continuation ->
  val lookup = AppExecutorUtil.getAppExecutorService().submit {
    val addresses = try { InetAddress.getAllByName(host).toList() }
    catch (_: UnknownHostException) { emptyList() }
    catch (_: SecurityException) { emptyList() }
    continuation.resume(addresses)
  }
  continuation.invokeOnCancellation { lookup.cancel(true) }
}

internal suspend fun localPreview(address: String, lookup: suspend (String) -> List<InetAddress> = ::resolveName): Boolean {
  val host = URI(browserUrl(address) ?: return false).host.removeSuffix(".")
  if (loopbackName(host)) return true
  if (host.isEmpty() || host.contains('%')) return false
  val answers = withTimeoutOrNull(1000) { lookup(host) } ?: return false
  return answers.isNotEmpty() && answers.all { it.isLoopbackAddress }
}

/** [offered]: the user pressed something that offers [address]. False for one that they typed: it gives the agent no right. */
internal fun openLocalPreview(project: Project, threadId: String, address: String, offered: Boolean) {
  val url = browserUrl(address) ?: return
  if (project.isDisposed || ThreadSessions.getInstance().store.get(threadId) == null) return
  if (!browserEnabled()) {
    BrowserUtil.browse(url)
    return
  }
  val manager = FileEditorManager.getInstance(project)
  val tab = manager.openFiles.filterIsInstance<BrowserTabFile>().firstOrNull {
    it.threadId == threadId && !it.agentCreated && it.currentAddress == url
  }
  if (tab == null) {
    openBrowserTab(project, threadId, url, offered = offered)
    return
  }
  // A tab whose editor is not made yet takes it from its file.
  if (offered && !offerPreview(tab.tabId, url)) tab.offered = browserOrigin(url)
  manager.openFile(tab, true)
}

private fun mutedLabel() = JLabel().apply {
  putClientProperty("html.disable", true)
  foreground = JBColor(KitColor.InkMuted.light, KitColor.InkMuted.dark)
  border = JBUI.Borders.empty(KitSizes.CONTROL_ROOM / 2, KitSpace.s1_5)
}

internal fun openPreviewPopup(project: Project, threadId: String) {
  val store = ThreadSessions.getInstance().store
  if (project.isDisposed || store.get(threadId) == null) return
  val field = JBTextField().apply {
    emptyText.text = "An address on this computer, or pick a server"
    getAccessibleContext().accessibleName = "Preview address"
  }
  val rows = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }
  val hint = mutedLabel()
  val panel = JPanel(BorderLayout(0, JBUI.scale(KitSpace.s1_5))).apply {
    preferredSize = JBUI.size(448, 316)
    border = JBUI.Borders.empty(KitSpace.s2)
    add(field, BorderLayout.NORTH)
    add(JBScrollPane(rows).apply { border = BorderFactory.createEmptyBorder() }, BorderLayout.CENTER)
    add(hint, BorderLayout.SOUTH)
  }
  val popup = JBPopupFactory.getInstance().createComponentPopupBuilder(panel, field).setTitle("Open Preview")
    .setRequestFocus(true).setResizable(true).createPopup()
  val scope = CoroutineScope(Dispatchers.EDT)
  Disposer.register(popup) { scope.cancel() }

  fun choose(address: String, local: Boolean, offered: Boolean = false) {
    if (popup.isDisposed || project.isDisposed || store.get(threadId) == null) return
    popup.cancel()
    if (local) openLocalPreview(project, threadId, address, offered) else BrowserUtil.browse(address)
  }

  var outside: String? = null
  var generation = 0L
  field.document.addDocumentListener(object : DocumentListener {
    private fun changed() {
      generation++
      outside = null
      hint.text = ""
    }

    override fun insertUpdate(e: DocumentEvent) = changed()
    override fun removeUpdate(e: DocumentEvent) = changed()
    override fun changedUpdate(e: DocumentEvent) = changed()
  })
  field.addActionListener {
    val address = previewAddress(field.text)
    if (address == null) hint.text = "Enter a valid HTTP or HTTPS address."
    else if (outside == address || !browserEnabled()) choose(address, false)
    else {
      val request = ++generation
      hint.text = "Checking address…"
      scope.launch {
        val local = localPreview(address)
        if (request != generation || popup.isDisposed) return@launch
        if (local) choose(address, true)
        else {
          outside = address
          hint.text = "<html>j3 opens only addresses on this computer here.<br>Press Enter to open it in your browser.</html>"
          hint.putClientProperty("html.disable", false)
        }
      }
    }
  }

  val servers = PreviewServers.get()
  val prior = servers.found.value.revision
  rows.add(mutedLabel().apply { text = "Looking for servers…" })
  servers.scanNow()
  scope.launch {
    servers.found.collect { scan ->
      if (scan.revision == prior || popup.isDisposed) return@collect
      rows.removeAll()
      fun note(words: String) = rows.add(mutedLabel().apply {
        text = words
        alignmentX = 0f
      })
      if (scan.stale) note("Couldn’t check the servers. Any servers below are from the previous check.")
      else if (scan.servers.isEmpty()) note("No servers found.")
      for ((title, group) in pickerGroups(scan.servers, threadId)) {
        note(title)
        for (server in group) {
          val detail = serverNote(server, threadId) { store.get(it)?.title }
          rows.add(JButton().apply {
            layout = BorderLayout(JBUI.scale(KitSpace.s2), 0)
            border = JBUI.Borders.empty(KitSpace.s0_5, KitSpace.s1_5)
            alignmentX = 0f
            maximumSize = Dimension(Int.MAX_VALUE, JBUI.scale(KitSizes.ROW1 + KitSizes.ROW_ROOM))
            putClientProperty("JButton.buttonType", "toolBarButton")
            add(JLabel(server.short, AllIcons.General.Web, JLabel.LEADING).apply {
              font = Font(Font.MONOSPACED, Font.PLAIN, font.size)
            }, BorderLayout.WEST)
            add(mutedLabel().apply { text = detail; horizontalAlignment = JLabel.TRAILING }, BorderLayout.CENTER)
            getAccessibleContext().accessibleName = server.short + " " + detail
            addActionListener { choose(server.address, true, offered = true) }
          })
        }
      }
      rows.revalidate()
      rows.repaint()
    }
  }
  popup.showCenteredInCurrentWindow(project)
}
