package j3.agents.acp

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AcpSessionTitleTest {
  @Test
  fun `supportsSessionTitle detects sessionCapabilities title object and rejects missing or null`() {
    assertTrue(supportsSessionTitleJson("""{"agentCapabilities":{"sessionCapabilities":{"title":{}}}}"""))
    assertFalse(supportsSessionTitleJson("""{"agentCapabilities":{"sessionCapabilities":{"title":null}}}"""))
    assertFalse(supportsSessionTitleJson("""{"agentCapabilities":{"sessionCapabilities":{}}}"""))
    assertFalse(supportsSessionTitleJson("""{"agentCapabilities":{}}"""))
    assertFalse(supportsSessionTitleJson("""{}"""))
    assertFalse(supportsSessionTitleJson("""not json"""))
  }

  @Test
  fun `supportsSessionTitle ignores session_info_update notifications`() {
    assertFalse(supportsSessionTitleJson("""{"update":{"sessionUpdate":"session_info_update","title":"Agent Title"}}"""))
  }
}
