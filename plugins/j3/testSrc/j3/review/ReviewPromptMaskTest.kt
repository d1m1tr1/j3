package j3.review

import j3.ui.right.ChangeScope
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class ReviewPromptMaskTest {
  @Test
  fun `reviewPrompt and reviewTitle mask secrets including ones cut at 60 chars`() {
    val secret = "sk-ant-api03-1234567890abcdefghijklmnopqrstuvwxyz"
    val fullPrompt = "Please inspect the configuration value $secret right now and verify"
    val cutTitle = fullPrompt.take(60)
    val ask = ReviewAsk("t1", cutTitle, ChangeScope.UNCOMMITTED, null, 1, "/repo")
    val prompt = reviewPrompt(ask, firstPrompt = fullPrompt, secrets = listOf(secret))
    assertFalse(prompt.contains("sk-ant-api03"), "secret leaked in reviewPrompt: $prompt")
    val heading = reviewTitle(cutTitle, firstPrompt = fullPrompt, secrets = listOf(secret))
    assertFalse(heading.contains("sk-ant-api03"), "secret leaked in reviewTitle: $heading")
  }
}
