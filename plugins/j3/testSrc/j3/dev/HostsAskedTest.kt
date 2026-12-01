package j3.dev

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class HostsAskedTest {
  @Test
  fun `the host of a request is read from the lines the JDK's connection writes, and nothing else of them`() {
    assertEquals("plugins.example.org", hostOf("ProxySelector Request for https://plugins.example.org/api/x?build=1"))
    assertEquals("a.example.org", hostOf("sun.net.www.MessageHeader@1f 6 pairs: {GET /files HTTP/1.1: null}{User-Agent: x}{Host: a.example.org}{Accept: */*}"))
    assertEquals("a.example.org", hostOf("{Host: a.example.org:8443}"))
    assertNull(hostOf("sun.net.www.MessageHeader@1f 2 pairs: {HTTP/1.1 200 OK: null}{Content-Type: text/html}"))
    assertNull(hostOf("Redirected from x"))
    assertNull(hostOf("ProxySelector Request for not a uri"))
    assertNull(hostOf("{Host: " + "h".repeat(400) + "}"))
  }
}
