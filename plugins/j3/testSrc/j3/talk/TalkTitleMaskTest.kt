package j3.talk

import j3.sessions.titleWithoutSecrets
import j3.threads.ThreadState
import kotlinx.serialization.json.buildJsonObject
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class TalkTitleMaskTest {
  @Test
  fun `wrapForAgent, mayDeliver and list_threads mask session secrets and secrets cut at 60 chars`() {
    val sessionSecret = "sess-secret-value-not-token-shaped-998877"
    val fullPrompt = "Please inspect this sensitive value $sessionSecret right now and verify"
    val cutTitle = fullPrompt.take(60)
    val from = ThreadFacts("t1", cutTitle, "Claude", "/repo", ThreadState.SETTLED, "main", archived = false)
    val self = ThreadFacts("t2", "Other", "Claude", "/repo", ThreadState.IDLE, "main", archived = false)
    val masked = titleWithoutSecrets(cutTitle, fullPrompt, listOf(sessionSecret))
    assertFalse(masked.contains("sess-secret"), "titleWithoutSecrets leaked: $masked")

    val wrapped = wrapForAgent(from, "hello", masked)
    assertFalse(wrapped.contains("sess-secret"), "secret leaked in wrapForAgent: $wrapped")

    val refused = mayDeliver(Level.ALLOWED, self, from, Counts(0, 0, 0), masked) as Delivery.Refuse
    assertFalse(refused.reason.contains("sess-secret"), "secret leaked in mayDeliver: ${refused.reason}")

    val listed = toolAnswer(TOOL_LIST, buildJsonObject {}, self, listOf(self, from.copy(state = ThreadState.IDLE))) {
      titleWithoutSecrets(it.title, fullPrompt, listOf(sessionSecret))
    } as ToolReply.Text
    assertFalse(listed.text.contains("sess-secret"), "secret leaked in list_threads: ${listed.text}")
  }
}
