package j3.ui.web

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What is drawn of an address while it is not edited, and what leaves the bar at which width (B1). */
class AddressTextTest {
  /** Each character is one wide. */
  private fun fit(text: AddressText, room: Int) = fitAddress(text, room) { it.length }
  private fun AddressText.whole() = before + strong + after

  @Test
  fun `the scheme, www and a lone slash are hidden`() {
    assertEquals(AddressText("", "tern.example", ""), addressText("https://www.tern.example/"))
    assertEquals(AddressText("", "tern.example", ""), addressText("https://WWW.tern.example"))
    assertEquals(AddressText("", "localhost:5173", "/shop?a=b#c"), addressText("http://localhost:5173/shop?a=b#c"))
    assertEquals(AddressText("", "tern.example:8443", "/?a=b"), addressText("https://www.tern.example:8443/?a=b"))
    assertEquals(AddressText("", "www.com", ""), addressText("https://www.com/"))
    assertEquals(AddressText("", "www.localhost", ""), addressText("https://www.localhost/"))
    assertEquals(AddressText("", "[::1]:3000", "/a"), addressText("http://[::1]:3000/a"))
    assertEquals(AddressText("", "", ""), addressText(""))
  }

  @Test
  fun `what is not an address is drawn as it is`() {
    assertEquals(AddressText("", "winter coats", ""), addressText("winter coats"))
  }

  @Test
  fun `an xn-- host stays`() {
    assertEquals("xn--pple-43d.example", addressText("https://xn--pple-43d.example/login").strong)
  }

  @Test
  fun `a file has its folder and its name`() {
    assertEquals(AddressText("docs/reports/", "a.html", ""), addressText("https://x.j3-local.invalid/docs/reports/a.html", "docs/reports/a.html"))
    assertEquals(AddressText("", "a.html", ""), addressText("https://x.j3-local.invalid/a.html", "a.html"))
    // A name cannot turn the text around it: a mark of the direction is drawn as a replacement.
    assertEquals("a�lmth.exe", addressText("", "a‮lmth.exe").strong)
  }

  @Test
  fun `a long path is cut at its end and the host is whole`() {
    val text = addressText("http://127.0.0.1:8765/2026-12-23-message-suggestions/MessageSuggestions.html")
    assertEquals(text, fit(text, text.whole().length))
    val cut = fit(text, 24)
    assertEquals(AddressText("", "127.0.0.1:8765", "/2026-12-…"), cut)
    assertEquals(AddressText("", "127.0.0.1:8765", "…"), fit(text, 15))
    assertEquals(AddressText("", "127.0.0.1:8765", ""), fit(text, 14))
  }

  @Test
  fun `a host that does not fit is cut at its start`() {
    val text = addressText("https://accounts.google.com.evil.example/login")
    val cut = fit(text, 14)
    assertEquals(AddressText("", "….evil.example", ""), cut)
    for (room in 0..60) {
      val drawn = fit(text, room)
      assertTrue(drawn.whole().length <= room, "room $room: $drawn")
      if (drawn.strong != text.strong) assertTrue(drawn.after.isEmpty() && text.strong.endsWith(drawn.strong.removePrefix("…")), "$drawn")
    }
  }

  @Test
  fun `the folder of a file is cut before its name`() {
    val text = addressText("", "docs/reports/2026-12-23/cart-report.html")
    assertEquals(AddressText("docs/rep…", "cart-report.html", ""), fit(text, 25))
    assertEquals(AddressText("", "cart-report.html", ""), fit(text, 16))
    assertEquals(AddressText("", "…report.html", ""), fit(text, 12))
  }

  @Test
  fun `a cut never leaves half of a character`() {
    val text = AddressText("", "a😀b", "/😀😀")
    for (room in 0..12) for (part in fit(text, room).let { listOf(it.strong, it.after) }) {
      assertFalse(part.trimEnd('…').lastOrNull()?.isHighSurrogate() == true, "$room: $part")
      assertFalse(part.trimStart('…').firstOrNull()?.isLowSurrogate() == true, "$room: $part")
    }
  }

  @Test
  fun `the parts at each width`() {
    val all = BarPart.entries.toSet()
    assertEquals(all, barParts(560))
    val named = all - BarPart.THREAD_NAME
    assertEquals(named, barParts(559))
    assertEquals(named, barParts(440))
    val small = named - setOf(BarPart.OPEN, BarPart.TOOLS)
    assertEquals(small, barParts(439))
    assertEquals(small, barParts(340))
    assertEquals(setOf(BarPart.RELOAD), barParts(339))
    assertEquals(setOf(BarPart.RELOAD), barParts(300))
    assertEquals(emptySet<BarPart>(), barParts(299))
  }
}
