package j3.ui.web

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PreviewRetryTest {
  private val server = FoundServer(Listener(50, 5173, "node"), "thread")
  private val down = BrowserState(address = "http://localhost:5173/shop", unavailable = true)
  private val ready = down.copy(unavailable = false)
  private fun available(n: Long) = PreviewScan(listOf(server), revision = n)
  private fun absent(n: Long) = PreviewScan(revision = n)

  @Test
  fun anOwnedListenerReturnsAndTriggersOnlyOneReload() {
    val retry = PreviewRetry("thread", false)
    assertFalse(retry.observe(ready, available(1)) { true })
    assertFalse(retry.observe(down, available(1)) { true })
    assertFalse(retry.observe(down, absent(2)) { true })
    assertTrue(retry.waiting)
    assertFalse(retry.observe(down, available(3).copy(stale = true)) { true })
    assertTrue(retry.observe(down, available(4)) { true })
    assertFalse(retry.waiting)
    assertFalse(retry.observe(down, available(4)) { true })
    assertFalse(retry.observe(down, available(5)) { true })
  }

  @Test
  fun noProbesForUnownedIdleStaleOrAmbiguousServers() {
    val other = server.copy(threadId = "other")
    for (servers in listOf(listOf(other), listOf(server, other), listOf(server.copy(threadId = null)))) {
      val retry = PreviewRetry("thread", false)
      assertFalse(retry.observe(down, available(1)) { true })
      assertFalse(retry.observe(down, absent(2)) { true })
      assertFalse(retry.observe(down, PreviewScan(servers, revision = 3)) { true })
      assertFalse(retry.observe(down, available(4)) { true })
    }
    val retry = PreviewRetry("thread", false)
    assertFalse(retry.observe(down, absent(1)) { true })
    assertFalse(retry.observe(down, available(2)) { true })
    assertFalse(retry.observe(down, absent(3).copy(stale = true)) { true })
    assertFalse(retry.observe(down, available(4)) { true })
    assertFalse(retry.observe(down, absent(5)) { true })
    assertFalse(retry.observe(down, available(6)) { false })
  }

  @Test
  fun noReloadForPrivateControlledBusyOrUnrelatedPages() {
    val states = listOf(
      down.copy(control = BrowserControl.USER), down.copy(control = BrowserControl.AGENT), down.copy(loading = true),
      down.copy(address = "https://example.org:5173/"), down.copy(address = "http://localhost/"),
      down.copy(address = "http://localhost:8080/"), down.copy(address = "http://localhost:5173/another"),
      down.copy(notice = "Blocked"), ready,
    )
    for (state in states + down) {
      val retry = PreviewRetry("thread", privateTab = state == down)
      assertFalse(retry.observe(ready, available(1)) { true })
      assertFalse(retry.observe(down, absent(2)) { true })
      assertFalse(retry.observe(state, available(3)) { true })
    }
  }

  @Test
  fun aProcessMayRestartBetweenTwoChecks() {
    val retry = PreviewRetry("thread", false)
    val newServer = server.copy(listener = server.listener.copy(pid = 51))
    assertFalse(retry.observe(ready, available(1)) { true })
    assertTrue(retry.observe(down, PreviewScan(listOf(newServer), revision = 2)) { true })
    assertFalse(retry.observe(down, PreviewScan(listOf(newServer), revision = 3)) { true })
  }
}
