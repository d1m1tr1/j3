package j3.agents

import j3.agents.acp.normaliseIncoming
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class AcpWireFixesTest {
  @Test
  fun `an object valued auth status in the initialize result becomes true`() {
    val line = """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":1,"agentCapabilities":{"auth":{"logout":{},"status":{}},"loadSession":true}}}"""
    assertEquals(
      """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":1,"agentCapabilities":{"auth":{"logout":{},"status":true},"loadSession":true}}}""",
      normaliseIncoming(line),
    )
  }

  @Test
  fun `a boolean auth status is left as it is`() {
    val line = """{"jsonrpc":"2.0","id":1,"result":{"agentCapabilities":{"auth":{"status":false}}}}"""
    assertSame(line, normaliseIncoming(line))
  }

  @Test
  fun `other messages pass through untouched`() {
    val line = """{"jsonrpc":"2.0","method":"session/update","params":{"status":{}}}"""
    assertSame(line, normaliseIncoming(line))
  }

  @Test
  fun `text that is not json passes through untouched`() {
    val line = "agentCapabilities {not json"
    assertSame(line, normaliseIncoming(line))
  }
}
