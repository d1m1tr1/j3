package j3.ui.web

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** The one icon before the address and its card (B2). */
class PageMarkTest {
  private fun mark(address: String, loading: Boolean = false, unavailable: Boolean = false, certificate: Boolean = false, file: Boolean = false, edited: Boolean = false, loaded: Boolean = true) =
    pageMark(BrowserState(address, loading = loading, unavailable = unavailable, certificate = certificate, loaded = loaded), file, edited)

  @Test
  fun `each mark for its state`() {
    assertEquals(PageMark.NEW, mark(""))
    assertEquals(PageMark.FILE, mark("https://x.j3-local.invalid/a.html", file = true))
    assertEquals(PageMark.FILE, mark("https://x.j3-local.invalid/a.html", file = true, loading = true))
    for (own in listOf("http://localhost:5173/", "https://localhost/", "http://shop.localhost:3000/", "http://127.0.0.1:8765/a", "http://[::1]:3000/")) {
      assertEquals(PageMark.THIS_COMPUTER, mark(own), own)
    }
    for (open in listOf("http://192.168.1.4/", "http://old.tern.example/stock", "http://nas.lan/")) assertEquals(PageMark.NOT_SECURE, mark(open), open)
    assertEquals(PageMark.SECURE, mark("https://tern.example/coats"))
    assertEquals(PageMark.LOADING, mark("https://tern.example/coats", loading = true))
    assertEquals(PageMark.LOADING, mark("http://localhost:5173/", loading = true))
    assertEquals(PageMark.NO_ANSWER, mark("https://tern.example/", unavailable = true))
    assertEquals(PageMark.CERTIFICATE, mark("https://shop.tern.example/", unavailable = true, certificate = true))
    assertEquals(PageMark.CERTIFICATE, mark("https://shop.tern.example/", loading = true, certificate = true))
  }

  @Test
  fun `an edited text and a page that was never loaded have the search mark`() {
    assertEquals(PageMark.NEW, mark("https://tern.example/", edited = true))
    assertEquals(PageMark.NEW, mark("https://shop.tern.example/", certificate = true, edited = true))
    assertEquals(PageMark.NEW, mark("https://x.j3-local.invalid/a.html", file = true, edited = true))
    assertEquals(PageMark.NEW, mark("https://tern.example/", loaded = false))
    assertEquals(PageMark.LOADING, mark("https://tern.example/", loaded = false, loading = true))
    // j3 answers for this host by itself, in any tab: no certificate was there.
    for (own in listOf("https://j3-local.invalid/", "https://x.j3-local.invalid/a")) assertEquals(PageMark.NEW, mark(own), own)
  }

  @Test
  fun `the cards say what the board says`() {
    assertEquals(
      PageCard("Secure", "The connection is encrypted and the certificate is valid.", listOf("Site" to "tern.example", "Sign-ins" to "Kept in j3 for your own tabs"), null),
      pageCard(PageMark.SECURE, "https://tern.example/coats/winter", null, privateTab = false))
    assertEquals(
      PageCard("Not secure", "The connection is not encrypted. Others on the network can read what you send.",
               listOf("Site" to "old.tern.example", "Sign-ins" to "Private tab. They go when it closes"), null),
      pageCard(PageMark.NOT_SECURE, "http://old.tern.example/stock", null, privateTab = true))
    assertEquals(
      PageCard("Page of this computer", "The server of this page runs on this computer.", listOf("Site" to "127.0.0.1:8765", "Sign-ins" to "Private tab. They go when it closes"), null),
      pageCard(PageMark.THIS_COMPUTER, "http://127.0.0.1:8765/a", null, privateTab = true))
    assertEquals(
      PageCard("Certificate problem", "The certificate of shop.tern.example could not be verified, so j3 did not open the page.", emptyList(), CardLink.SYSTEM_BROWSER),
      pageCard(PageMark.CERTIFICATE, "https://shop.tern.example/", null, privateTab = false))
    assertEquals(
      PageCard("Page from a file", "It shows a file of this thread and loads nothing from the web.", listOf("File" to "docs/reports/2026-12-23/cart-report.html"), CardLink.SHOW_IN_FILES),
      pageCard(PageMark.FILE, "https://x.j3-local.invalid/a", "docs/reports/2026-12-23/cart-report.html", privateTab = true))
    assertEquals(
      PageCard("No answer", "The server at localhost:5173 does not answer.", emptyList(), CardLink.TRY_AGAIN),
      pageCard(PageMark.NO_ANSWER, "http://localhost:5173/shop", null, privateTab = false))
    assertNull(pageCard(PageMark.NEW, "", null, privateTab = false))
    assertNull(pageCard(PageMark.LOADING, "https://tern.example/", null, privateTab = false))
  }

  @Test
  fun `a problem is said once for each change`() {
    val good = BrowserState("https://tern.example/")
    val bad = BrowserState("https://shop.tern.example/", unavailable = true, certificate = true)
    val down = BrowserState("http://localhost:5173/", unavailable = true)
    assertEquals("Certificate problem, the page was not opened", browserSaid(good, bad))
    assertNull(browserSaid(bad, bad.copy(back = true)))
    assertEquals("The server at localhost:5173 does not answer", browserSaid(good, down))
    assertEquals("The server at localhost:5173 does not answer", browserSaid(bad, down))
    assertEquals("The server at localhost:3000 does not answer", browserSaid(down, down.copy(address = "http://localhost:3000/")))
    assertNull(browserSaid(down, good))
    assertNull(browserSaid(good, good.copy(loading = true)))
  }
}
