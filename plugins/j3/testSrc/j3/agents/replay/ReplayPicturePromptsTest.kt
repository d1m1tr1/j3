package j3.agents.replay

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReplayPicturePromptsTest {
  @Test
  fun `each message of the dev command pictures gets one short answer and asks nothing`() {
    assertEquals(3, PICTURE_PROMPTS.size)
    for (prompt in PICTURE_PROMPTS) {
      val steps = ReplayScenarios.byPrompt(prompt)
      assertEquals(1, steps.size, prompt)
      assertTrue(steps.single() is ReplayStep.Send, prompt)
    }
    // A second line after the words, as the board has it, changes nothing.
    assertEquals(1, ReplayScenarios.byPrompt(PICTURE_PROMPTS.first() + "\nbecause thread not showing working status").size)
  }

  @Test
  fun `what j3 tells the agent gets one short answer and asks nothing`() {
    for (kind in j3.threads.DurableKind.entries) {
      val told = j3.threads.formatDurableText(j3.threads.DurableMessage("m1", "The user answered your questions.", kind))
      assertTrue(ReplayScenarios.byPrompt(told).singleOrNull() is ReplayStep.Send, told)
    }
  }

  @Test
  fun `any other message plays the showcase as before`() {
    assertTrue(ReplayScenarios.byPrompt("what do you see").size > 1)
  }

  @Test
  fun `the first message of the start drawing reads a file, runs the tests, works on, and asks nothing`() {
    val steps = ReplayScenarios.byPrompt(REVIEW_FEED_PROMPT + " Read internal/pricing/feed.go and its tests.")
    val titles = steps.mapNotNull { ((it as? ReplayStep.Send)?.update as? com.agentclientprotocol.model.SessionUpdate.ToolCall)?.title }
    assertEquals(listOf("Read internal/pricing/feed.go", "go test ./internal/pricing/..."), titles)
    assertTrue(steps.any { it is ReplayStep.Hold }, "it works on long enough to be drawn and stopped")
    assertTrue(steps.none { it is ReplayStep.Ask || it is ReplayStep.Question })
  }
}
