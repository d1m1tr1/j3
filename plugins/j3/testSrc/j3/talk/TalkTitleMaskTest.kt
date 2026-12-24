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

  @Test
  fun `startedThreads masks a child title containing a session secret from child or parent`() {
    val childSecret = "child-only-secret-not-token-shaped-112233"
    val parentSecret = "parent-only-secret-not-token-shaped-445566"
    val self = ThreadFacts("p1", "Parent", "Claude", "/repo", ThreadState.IDLE, "main", archived = false)
    val child = j3.threads.J3Thread(
      "c1", "Use $childSecret and $parentSecret", "/repo", "claude", null,
      state = ThreadState.IDLE, sessionId = null, createdAt = 1, updatedAt = 2,
      startedBy = j3.threads.StartedBy("p1", "Parent"),
    )
    val facts = ThreadFacts(child.id, child.title, "Claude", "/repo", ThreadState.IDLE, null, archived = false)
    val report = startedThreads(
      self,
      listOf(child),
      messaging = true,
      facts = { facts },
      canStop = { false },
      titleOf = { c -> titleWithoutSecrets(c.title, c.firstPrompt, listOf(childSecret, parentSecret)) },
    )
    assertFalse(report.contains("child-only-secret"), "child secret leaked: $report")
    assertFalse(report.contains("parent-only-secret"), "parent secret leaked: $report")
  }
}
