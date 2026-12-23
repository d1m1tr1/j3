package j3.ui.web

import com.intellij.openapi.project.Project
import j3.browser.WebCommand
import j3.browser.WebEdit
import j3.browser.WebEngine
import j3.browser.WebEvents
import j3.browser.WebPage
import j3.browser.WebReply
import kotlinx.coroutines.CompletableDeferred
import javax.swing.JPanel

/** A project that is there and answers nothing else. */
internal fun testProject(): Project = java.lang.reflect.Proxy.newProxyInstance(TestEngine::class.java.classLoader, arrayOf(Project::class.java)) { _, method, _ ->
  if (method.name == "isDisposed") false else null
} as Project

/** An engine without a browser. [live]: its pages tell of a navigation as the real one does; otherwise the test tells everything. */
internal class TestEngine(private val live: Boolean) : WebEngine {
  var events: WebEvents? = null
    private set
  val pages = mutableListOf<TestPage>()
  override fun open(ownerThread: String, privateProfile: Boolean, events: WebEvents): WebPage {
    this.events = events
    return TestPage(events, live).also(pages::add)
  }
  override fun closeThread(ownerThread: String) {}
}

internal class TestPage(private val events: WebEvents, private val live: Boolean) : WebPage {
  override val component = JPanel()
  var gate: CompletableDeferred<Unit>? = null
  val went = mutableListOf<String>()
  val done = mutableListOf<WebCommand>()
  var document = 0L
    private set
  var address = ""
    private set

  override suspend fun startAgentVisit(url: String, allowed: () -> Boolean): Boolean {
    gate?.await()
    if (!allowed()) return false
    navigate(url)
    return true
  }

  var onNavigate: () -> Unit = {}
  override fun navigate(url: String) {
    went += url
    if (live) begins()
    onNavigate()
  }

  /** A new document of the main page begins. The one before is still shown. */
  fun begins() = events.moved(address, ++document)

  /** The page at [url] is there, and with [whole] all of it. */
  fun arrives(url: String, whole: Boolean = true) {
    begins()
    if (url != address) document++
    address = url
    events.moved(url, document, fresh = true)
    tells(loading = true)
    if (whole) tells(loading = false)
  }

  /** The page that is there changes its address by itself. */
  fun changes(url: String) {
    address = url
    events.moved(url, ++document)
  }

  fun tells(loading: Boolean, document: Long = this.document) = events.state(address, "", loading, false, false, document)

  override fun back() {}
  override fun forward() {}
  override fun reload() { if (live) begins() }
  override fun stop() {}
  override fun find(text: String, forward: Boolean) {}
  var zoomed = 100
  override fun zoomTo(percent: Int) { zoomed = percent }
  override fun developerTools() {}
  val edits = mutableListOf<String>()
  var frameGone = false
  override fun holds(spot: Long) = !frameGone
  override fun edit(edit: WebEdit, spot: Long): Boolean {
    if (frameGone) return false
    edits += "$edit $spot"
    return true
  }
  var onShot: () -> Unit = {}
  override suspend fun picture(spot: Long): ByteArray? {
    onShot()
    return byteArrayOf(7).takeIf { spot == 7L }
  }
  override suspend fun screenshot(document: Long): ByteArray? {
    if (document != this.document) return null
    onShot()
    return byteArrayOf(1, 2)
  }
  override fun download(url: String, document: Long) { edits += url }
  override suspend fun perform(command: WebCommand, document: Long, allowed: () -> Boolean): WebReply {
    if (!allowed() || document != this.document) return WebReply("stale", error = true)
    done += command
    if (command is WebCommand.Navigate) {
      events.agentGoes()
      navigate(command.url)
    }
    return WebReply("done")
  }
  override fun dispose() {}
}
