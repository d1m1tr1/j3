package j3.ui.web

import j3.threads.ThreadState
import j3.ui.RowAct
import j3.ui.rowMenu
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.time.Instant

class PreviewOfferTest {
  private val server = FoundServer(Listener(41, 5173, "node"), "a")
  private val root = PreviewRoot("a", 40, Instant.EPOCH, agent = true)

  @Test
  fun addressesNeverSearchOrOpenArbitrarySchemes() {
    assertEquals("http://localhost:5173", previewAddress("localhost:5173"))
    assertEquals("http://shop.localhost:8443", previewAddress("shop.localhost:8443"))
    assertEquals("https://example.com", previewAddress("example.com"))
    assertEquals("http://[::1]", previewAddress("::1"))
    assertEquals("https://localhost:8000/a?b", previewAddress("https://localhost:8000/a?b"))
    for (bad in listOf("data:text/plain,a", "file:///a", "0.0.0.0", "javascript:alert(1)", "http://a@b", "/file", "a page")) {
      assertNull(previewAddress(bad), bad)
    }
  }

  @Test
  fun hostsCannotSmuggleCredentialsOrChooseAProtocolHandler() {
    for (bad in listOf("javascript:80", "j3:123", "data:99", "file:1", "not https", "//evil", "https://me:token@localhost")) {
      assertNull(previewAddress(bad), bad)
    }
  }

  @Test
  fun aNameIsLocalOnlyWhenAllAnswersAreLoopback() = runTest {
    val loop = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    val other = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 2))
    for (name in listOf("LOCALHOST.", "user.localhost", "127.3.5.4", "[::1]")) {
      assertTrue(localPreview("http://$name") { error("Unexpected lookup") })
    }
    assertTrue(localPreview("http://custom") { listOf(loop) })
    assertFalse(localPreview("http://custom") { listOf(loop, other) })
    assertFalse(localPreview("http://localhost.example.com") { listOf(other) })
    assertFalse(localPreview("http://127.0.0.1.nip.io") { emptyList() })
    assertFalse(localPreview("http://custom") { kotlinx.coroutines.delay(1500); listOf(loop) })
  }

  @Test
  fun listingFiltersInterfacesAndDeduplicatesTheSameSocketAcrossFamilies() {
    val text = "p41\ncnode\nn*:5173\nn[::1]:5173\nn192.168.0.2:6000\nn127.1.2.3:5000\np42\ncgo\nn0.0.0.0:80\nn*:99999"
    assertEquals(listOf(Listener(41, 5173, "node"), Listener(41, 5000, "node"), Listener(42, 80, "go")), lsofListeners(text))
  }

  @Test
  fun j3ItsHelpersAndReusedProcessIdsStayOut() {
    val start = Instant.ofEpochSecond(1)
    val before = ProcessTree(mapOf(41L to start, 42L to start, 43L to start), mapOf(41L to root, 43L to root))
    val after = before.copy(started = before.started + (43L to start.plusSeconds(1)))
    val sockets = (40L..44L).map { server.listener.copy(pid = it) }
    val found = identify(sockets, before, after, self = 40)
    assertEquals(listOf(server.copy(agent = true), FoundServer(sockets.last(), null)), found)
  }

  @Test
  fun menuAllowsOneManualScanWithTheBrowserOff() {
    val thread = j3.threads.J3Thread("a", "Hello", "/x", "codex", null, ThreadState.IDLE, null, 0, 0)
    val menu = rowMenu(thread, false, false, browser = false, preview = true)
    assertEquals("Open Preview…", menu.single { it.act == RowAct.PREVIEW }.text)
    assertFalse(menu.any { it.act == RowAct.BROWSER })
  }

  @Test
  fun groupsUseThreadOwnershipAndTheOfferHonorsDismissals() {
    val smaller = server.copy(listener = Listener(42, 3000, "go"))
    val docs = FoundServer(Listener(43, 2000, "go"), "b")
    val other = FoundServer(Listener(44, 1000, "python"), null)
    val all = listOf(server, docs, smaller, other)
    val groups = pickerGroups(all, "a")
    assertEquals(listOf("This thread", "Other threads", "Not started by a thread"), groups.map { it.first })
    assertEquals(listOf(smaller, server), groups.first().second)
    assertEquals("Docs · go", serverNote(docs, "a") { "Docs" })
    assertEquals("python, pid 44", serverNote(other, "a") { "Docs" })
    assertEquals(smaller, offerFor(all, "a", emptySet()))
    assertEquals(server, offerFor(all, "a", setOf(smaller.address)))
    assertNull(offerFor(all, "c", emptySet()))
    assertNull(offerFor(all, "a", setOf(server.address, smaller.address)))
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun automaticChecksNeedWorkAndFailedChecksDoNotEraseTheLastList() = runTest {
    val requests = Channel<Unit>(Channel.CONFLATED)
    val found = MutableStateFlow(PreviewScan())
    var work = false
    var on = true
    var calls = 0
    backgroundScope.launch {
      previewLoop(requests, found, { on }, { listOf(root) }, { work }) {
        calls++
        if (calls == 2) null else listOf(server)
      }
    }
    advanceTimeBy(3001)
    assertEquals(0, calls)
    work = true
    advanceTimeBy(3000)
    assertEquals(1, calls)
    assertFalse(found.value.stale)
    advanceTimeBy(3000)
    assertTrue(found.value.stale)
    assertEquals(listOf(server), found.value.servers)
    work = false
    advanceTimeBy(6000)
    assertEquals(2, calls)
    on = false
    work = true
    advanceTimeBy(3000)
    assertEquals(2, calls)
    requests.send(Unit)
    runCurrent()
    assertEquals(3, calls)
    assertFalse(found.value.stale)
    advanceTimeBy(6000)
    assertEquals(3, calls)
  }
}
