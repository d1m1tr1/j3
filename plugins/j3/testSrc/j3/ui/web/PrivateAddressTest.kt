package j3.ui.web

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PrivateAddressTest {
  @Test
  fun `local, private and link-local addresses are private`() {
    for (url in listOf(
      "http://localhost:3000/", "http://app.localhost/", "http://127.0.0.1/", "http://127.1.2.3:8080/x",
      "http://10.0.0.1/", "http://172.16.0.1/", "http://172.31.255.255/", "http://192.168.1.1/admin",
      "http://169.254.169.254/latest/meta-data/", "http://100.64.0.1/", "http://0.0.0.0/", "http://224.0.0.1/",
      "http://[::1]:3000/", "http://[fe80::1]/", "http://[fd00::1]/", "http://[::ffff:192.168.1.1]/", "http://[::ffff:7f00:1]/",
      "http://[::]/", "http://[64:ff9b::a9fe:a9fe]/",
      "http://router/", "http://printer.local/", "http://db.internal/", "http://nas.lan/", "http://box.home.arpa/",
      "http://2130706433/", "http://0x7f000001/", "http://0177.0.0.1/", "http://127.1/", "http://192.168.1.1./",
      "http://LOCALHOST/", "http://metadata.google.internal/",
    )) {
      assertTrue(privateAddress(url), url)
    }
  }

  @Test
  fun `public names and addresses are not private`() {
    for (url in listOf(
      "https://example.com/", "https://www.github.com/login", "http://8.8.8.8/", "https://172.32.0.1/", "https://192.169.0.1/",
      "https://[2001:4860:4860::8888]/", "https://example.com:8443/a", "https://xn--bcher-kva.example/",
    )) {
      assertFalse(privateAddress(url), url)
    }
  }

  @Test
  fun `an address that cannot be classified counts as private`() {
    for (url in listOf("not a url", "file:///etc/passwd", "http://999.1.1.1/", "http://1.2.3.4.5/")) {
      assertTrue(privateAddress(url), url)
    }
  }

  @Test
  fun `the origin keeps the scheme, host and port in lower case`() {
    assertEquals("https://example.com", browserOrigin("https://Example.COM/a?b#c"))
    assertEquals("http://localhost:3000", browserOrigin("http://localhost:3000/x"))
    assertEquals("http://[::1]:3000", browserOrigin("http://[::1]:3000/"))
    assertEquals("https://example.com", browserOrigin("https://example.com:443/a"))
    assertEquals("http://example.com", browserOrigin("http://example.com.:80/a"))
    assertEquals("http://[::1]", browserOrigin("http://[0:0:0:0:0:0:0:1]/"))
    assertEquals("https://[2001:4860:4860::8888]", browserOrigin("https://[2001:4860:4860:0:0:0:0:8888]/"))
    assertNull(browserOrigin("javascript:alert(1)"))
  }

  @Test
  fun `the ask names only the site and gives the reason for a private address`() {
    val public = agentAccessText("https://example.com", private = false, thread = "Fix <login>")!!
    assertTrue("https://example.com" in public && "click" in public && "Fix &lt;login&gt;" in public)
    val local = agentAccessText("http://192.168.1.1:8080", private = true, thread = "T")!!
    assertTrue("http://192.168.1.1:8080" in local && "local network" in local)
    val long = "https://" + "a".repeat(70) + ".example.com:8443"
    assertTrue(long in agentAccessText(long, private = false, thread = "T")!!)
    for (text in listOf(public, local)) assertFalse(Regex("IntelliJ|IDEA|JetBrains").containsMatchIn(text))
    assertNull(agentAccessText("javascript:alert(1)", private = true, thread = "T"))
  }
}
