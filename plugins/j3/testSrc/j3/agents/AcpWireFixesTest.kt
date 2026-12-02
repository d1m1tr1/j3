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

  @Test
  fun `P15D - a permission option of a kind the protocol does not name is kept as a rejecting choice, its id and label as they are`() {
    val line = """{"jsonrpc":"2.0","id":7,"method":"session/request_permission","params":{"sessionId":"s","toolCall":{"toolCallId":"t"},"options":[{"optionId":"allow","name":"Allow","kind":"allow_once"},{"optionId":"later","name":"Ask me later","kind":"ask_later"}]}}"""
    assertEquals(
      """{"jsonrpc":"2.0","id":7,"method":"session/request_permission","params":{"sessionId":"s","toolCall":{"toolCallId":"t"},"options":[{"optionId":"allow","name":"Allow","kind":"allow_once"},{"optionId":"later","name":"Ask me later","kind":"reject_once"}]}}""",
      normaliseIncoming(line),
    )
    val known = """{"jsonrpc":"2.0","id":7,"method":"session/request_permission","params":{"options":[{"optionId":"a","name":"A","kind":"reject_always"}]}}"""
    assertSame(known, normaliseIncoming(known))
  }
}
