package j3.ui.chat

import j3.agents.ModelChoice
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ModelPickerTest {
  private val opus = ModelChoice("claude-opus-4", "Opus")
  private val sonnet = ModelChoice("claude-sonnet-4", "Sonnet")
  private val high = ModelChoice("high", "High")

  @Test
  fun `the button names the agent, the model and the effort`() {
    assertEquals("Claude Code · Opus · High", pickerLabel("Claude Code", opus, high))
  }

  @Test
  fun `what is not known is left out, the agent never`() {
    assertEquals("Claude Code · Opus", pickerLabel("Claude Code", opus, null))
    assertEquals("Claude Code · High", pickerLabel("Claude Code", null, high))
    assertEquals("Replay", pickerLabel("Replay", null, null))
    // A model the agent gave no name: nothing to show for it.
    assertEquals("Replay", pickerLabel("Replay", ModelChoice("m", " "), ModelChoice("e", "")))
  }

  @Test
  fun `a long model name is shown as it is`() {
    val long = ModelChoice("x", "GPT-5.2 Codex Max (preview, extended context window)")
    assertEquals("Codex · GPT-5.2 Codex Max (preview, extended context window) · High", pickerLabel("Codex", long, high))
  }

  @Test
  fun `models are searched by name and by id, whatever the case`() {
    val models = listOf(opus, sonnet, ModelChoice("replay-fast", "Replay Fast"))
    assertEquals(listOf(opus), filterModels(models, "OPU"))
    assertEquals(listOf(opus, sonnet), filterModels(models, "claude"))
    assertEquals(listOf(sonnet), filterModels(models, " sonnet-4 "))
    assertEquals(models, filterModels(models, ""))
    assertEquals(models, filterModels(models, "  "))
    assertEquals(emptyList<ModelChoice>(), filterModels(models, "gemini"))
  }

  @Test
  fun `the chosen model and effort are found by id, and missing ones are no choice`() {
    assertEquals(sonnet, chosen(listOf(opus, sonnet), "claude-sonnet-4"))
    assertEquals(null, chosen(listOf(opus, sonnet), "gone"))
    assertEquals(null, chosen(listOf(opus, sonnet), null))
    assertEquals(null, chosen(emptyList(), "claude-opus-4"))
  }

  @Test
  fun `the popup opens under the button, or above it when there is no room below, and stays in the window`() {
    // Room below.
    assertEquals(100 to 54, pickerPosition(anchorLeft = 100, anchorTop = 20, anchorBottom = 50, popupWidth = 300, popupHeight = 200, windowWidth = 1000, windowHeight = 800))
    // The composer sits at the bottom of the window: above the button.
    assertEquals(100 to 546, pickerPosition(anchorLeft = 100, anchorTop = 750, anchorBottom = 780, popupWidth = 300, popupHeight = 200, windowWidth = 1000, windowHeight = 800))
    // Too far right: moved in. Taller than the space above: at the top edge, not outside.
    assertEquals(700 to 0, pickerPosition(anchorLeft = 900, anchorTop = 150, anchorBottom = 180, popupWidth = 300, popupHeight = 700, windowWidth = 1000, windowHeight = 800))
    assertEquals(0 to 0, pickerPosition(anchorLeft = 10, anchorTop = 150, anchorBottom = 180, popupWidth = 3000, popupHeight = 700, windowWidth = 1000, windowHeight = 800))
  }
}
