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
  fun `the thread's own model has a row when the list lacks it`() {
    val own = ModelChoice("claude-opus-5-6", "claude-opus-5-6")
    assertEquals(listOf(opus, own), withOwnModel(listOf(opus), "claude-opus-5-6", gone = false))
    assertEquals(listOf(opus), withOwnModel(listOf(opus), "claude-opus-5-6", gone = true))
    assertEquals(listOf(opus), withOwnModel(listOf(opus), opus.id, gone = false))
    assertEquals(listOf(opus), withOwnModel(listOf(opus), null, gone = false))
    assertEquals(emptyList<ModelChoice>(), withOwnModel(emptyList(), "claude-opus-5-6", gone = false))
  }

  @Test
  fun `the full ID of a Claude model is the row with its name`() {
    val five = ModelChoice("claude-opus-5-5", "Opus 5.5")
    val alias = ModelChoice("opus", "Opus 5.6")
    val haiku = ModelChoice("haiku", "Haiku 5")
    val list = listOf(alias, five, haiku)
    assertEquals("opus", j3.agents.listedModel("claude", "claude-opus-5-6", list))
    assertEquals("haiku", j3.agents.listedModel("claude", "claude-haiku-5-20270101", list))
    // An ID in the list is its own row, whatever its name.
    assertEquals("claude-opus-5-5", j3.agents.listedModel("claude", "claude-opus-5-5", list))
    // Another version, another context window, a name of two rows, another agent: the ID stays.
    for (id in listOf("claude-opus-5-7", "claude-opus-5", "claude-opus-5-6[1m]", "claude-opus-5-60", "opus-5-6", "opus")) {
      assertEquals(id, j3.agents.listedModel("claude", id, if (id == "opus") listOf(five) else list), id)
    }
    assertEquals("claude-opus-5-6", j3.agents.listedModel("claude", "claude-opus-5-6", list + ModelChoice("x", "Opus 5.6")))
    assertEquals("claude-opus-5-6", j3.agents.listedModel("copilot", "claude-opus-5-6", list))
    assertEquals(null, j3.agents.listedModel("claude", null, list))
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

  private fun known(found: Boolean, signedIn: Boolean?) = j3.agents.Readiness("a", null, null, null, j3.agents.AgentState(found, null, signedIn, ""))

  @Test
  fun `the right of an agent's row says what j3 knows of its sign-in, and nothing it did not check`() {
    assertEquals("signed in", signInText(known(found = true, signedIn = true)))
    assertEquals("set up…", signInText(known(found = false, signedIn = null)))
    assertEquals("set up…", signInText(known(found = false, signedIn = true)))
    assertEquals("set up…", signInText(known(found = true, signedIn = false)))
    assertEquals("checking…", signInText(null))
    assertEquals("checking…", signInText(j3.agents.Readiness("a", null, null, null, null)))
    // Found, and the sign-in was not found out: j3 does not claim what it did not check.
    assertEquals(null, signInText(known(found = true, signedIn = null)))
    assertEquals(SET_UP, signInText(known(found = false, signedIn = null)))
  }

  @Test
  fun `the chosen agent has a tick after what its row says, or alone`() {
    assertEquals("signed in ✓", agentRowRight("signed in", chosen = true))
    assertEquals("signed in", agentRowRight("signed in", chosen = false))
    assertEquals("✓", agentRowRight(null, chosen = true))
    assertEquals("", agentRowRight(null, chosen = false))
    assertEquals("set up… ✓", agentRowRight("set up…", chosen = true))
  }

  @Test
  fun `a section shows the session's own list, and without one the list that was kept, said to be kept`() {
    assertEquals(listOf(opus) to false, shownChoices(listOf(opus), listOf(sonnet)))
    assertEquals(listOf(sonnet) to true, shownChoices(emptyList(), listOf(sonnet)))
    assertEquals(emptyList<ModelChoice>() to false, shownChoices(emptyList(), null))
    assertEquals(emptyList<ModelChoice>() to false, shownChoices(emptyList(), emptyList()))
  }

  @Test
  fun `a kept list says whose it is and that it is from last time`() {
    assertEquals("As Claude Code listed them last time.", keptLine("Claude Code"))
    assertEquals("An older list. The new one comes when the adapter is downloaded.", pickerWord("older"))
  }

  @Test
  fun `a model ID has no space, a sensible length and a letter or a digit first`() {
    for (id in listOf("claude-opus-5-6", "claude-opus-5-6[1m]", "openai/gpt-6.2:beta", "o3", "x".repeat(200))) assertEquals(id, possibleModelId(id))
    assertEquals("claude-opus-5-6", possibleModelId(" claude-opus-5-6 "))
    for (text in listOf("", " ", "x", "opus 5", "/model", "-m", "opus\t5", "m\u202Eodel", "модель", "x".repeat(201))) assertEquals(null, possibleModelId(text), text)
  }

  private val sol = ModelChoice("gpt-6.2-sol", "GPT-6.2 Sol")
  private val terra = ModelChoice("gpt-6.1-terra", "GPT-6.1 Terra")

  @Test
  fun `the model section says what is known of the list, and is never empty and silent`() {
    // A list: no line.
    assertEquals(null, modelsNote(listOf(sol), started = false, checking = true, checkable = true, listedNone = false))
    // Looked for now.
    assertEquals(ModelsNote.LOOKING, modelsNote(emptyList(), started = false, checking = true, checkable = true, listedNone = false))
    // The agent answered with none: at its start, or in a check.
    assertEquals(ModelsNote.NONE, modelsNote(emptyList(), started = true, checking = false, checkable = false, listedNone = false))
    assertEquals(ModelsNote.NONE, modelsNote(emptyList(), started = false, checking = false, checkable = true, listedNone = true))
    // Not checked before its start: such a check would leave history.
    assertEquals(ModelsNote.NOT_CHECKED, modelsNote(emptyList(), started = false, checking = false, checkable = false, listedNone = false))
    // Checkable, but the check failed or has not run: listed at the start.
    assertEquals(ModelsNote.LATER, modelsNote(emptyList(), started = false, checking = false, checkable = true, listedNone = false))
  }

  @Test
  fun `the lines of the model section name the agent`() {
    assertEquals("Looking for the models of Codex…", modelsNoteText(ModelsNote.LOOKING, "Codex", leavesHistory = false))
    assertEquals("Antigravity lists no models here.", modelsNoteText(ModelsNote.NONE, "Antigravity", leavesHistory = true))
    assertEquals("Antigravity's default", agentDefault("Antigravity"))
    assertEquals("Listed once Antigravity has started. A check before that would leave a conversation in its history.",
                 modelsNoteText(ModelsNote.NOT_CHECKED, "Antigravity", leavesHistory = true))
    assertEquals("Listed once Gemini CLI has started. A check before that could leave a conversation in its history.",
                 modelsNoteText(ModelsNote.NOT_CHECKED, "Gemini CLI", leavesHistory = false))
    assertEquals(MODELS_LATER, modelsNoteText(ModelsNote.LATER, "Codex", leavesHistory = false))
  }

  @Test
  fun `a pick that the newest list lacks is named before sending, with what runs instead`() {
    val astra = ModelChoice("gpt-6.2-astra", "GPT-6.2 Astra")
    val gone = gonePick("gpt-6.2-astra", listOf(sol, terra), started = false, dropped = listOf(astra), current = "gpt-6.2-sol", agentName = "Codex")
    assertEquals(GonePick("gpt-6.2-astra", "GPT-6.2 Astra", "GPT-6.2 Sol"), gone)
    assertEquals("GPT-6.2 Astra is no longer offered by Codex. It will run GPT-6.2 Sol.", goneLine(gone!!, "Codex"))
    // No name kept, no own model known: the id, and the agent's default.
    assertEquals(GonePick("x-1", "x-1", "Codex's default"), gonePick("x-1", listOf(sol), started = false, dropped = emptyList(), current = null, agentName = "Codex"))
    // Offered, nothing picked, no list yet, or started (the thread says then what runs): no line.
    assertEquals(null, gonePick("gpt-6.2-sol", listOf(sol), started = false, dropped = emptyList(), current = null, agentName = "Codex"))
    assertEquals(null, gonePick(null, listOf(sol), started = false, dropped = emptyList(), current = null, agentName = "Codex"))
    assertEquals(null, gonePick("x-1", emptyList(), started = false, dropped = emptyList(), current = null, agentName = "Codex"))
    // Codex on bcbf119: a check found that the agent lists no model any more. The pick is gone, and its default runs.
    assertEquals(GonePick("x-1", "X One", "Codex's default"),
                 gonePick("x-1", emptyList(), started = false, dropped = listOf(ModelChoice("x-1", "X One")), current = null, agentName = "Codex", listedNone = true))
    assertEquals(null, gonePick("x-1", emptyList(), started = true, dropped = emptyList(), current = null, agentName = "Codex", listedNone = true))
    assertEquals(null, gonePick("x-1", listOf(sol), started = true, dropped = emptyList(), current = null, agentName = "Codex"))
  }
}
