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
  fun `any other message plays the showcase as before`() {
    assertTrue(ReplayScenarios.byPrompt("what do you see").size > 1)
  }
}
