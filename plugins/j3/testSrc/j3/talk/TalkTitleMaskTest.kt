package j3.talk

import j3.threads.ThreadState
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class TalkTitleMaskTest {
  @Test
  fun `wrapForAgent masks a secret in the sender title when caller supplies maskedTitle`() {
    val secret = "sk-ant-api03-1234567890abcdefghijklmnopqrstuvwxyz"
    val from = ThreadFacts("t1", "Use $secret", "Claude", "/repo", ThreadState.IDLE, "main", archived = false)
    val wrapped = wrapForAgent(from, "hello")
    assertFalse(wrapped.contains("sk-ant-api03"), "secret leaked in wrapForAgent: $wrapped")
  }
}
