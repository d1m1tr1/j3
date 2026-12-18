package j3.ui.web

import java.net.URI

/** Watch the existing scan. Only a fresh change of listener can trigger a retry, never a timer or a failed scan. */
internal class PreviewRetry(private val threadId: String, private val privateTab: Boolean) {
  private var address = ""
  private var revision = -1L
  private var previous: FoundServer? = null
  private var missing = false
  var waiting = false
    private set

  fun observe(state: BrowserState, scan: PreviewScan, active: (FoundServer) -> Boolean): Boolean {
    waiting = false
    val allowed = !privateTab && state.control == BrowserControl.NONE && state.notice == null
    val url = if (allowed) browserUrl(state.address)?.let(::URI) else null
    if (url == null || !loopbackName(url.host) || url.port < 1) {
      reset("")
      return false
    }
    if (address != state.address) reset(state.address)
    if (scan.stale || scan.revision == 0L) return false
    val matches = scan.servers.filter { it.listener.port == url.port }
    val server = matches.singleOrNull()
    if (matches.isNotEmpty() && (server == null || server.threadId != threadId || !active(server))) {
      reset("")
      return false
    }

    val fresh = scan.revision > revision
    revision = scan.revision
    val old = previous
    if (server == null) {
      missing = state.unavailable && !state.loading && old != null && active(old)
      waiting = missing
      return false
    }
    val changed = missing || old != null && old.listener.pid != server.listener.pid
    previous = server
    missing = false
    return state.unavailable && !state.loading && fresh && changed
  }

  private fun reset(next: String) {
    address = next
    revision = -1L
    previous = null
    missing = false
  }
}
