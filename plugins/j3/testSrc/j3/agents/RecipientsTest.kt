package j3.agents

import j3.settings.CustomAgent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RecipientsTest {
  @Test
  fun `each agent of the catalogue that j3 starts has a recipient`() {
    fun of(id: String, name: String = id) = recipientOf(AgentDefinition(id, name, learnsModes = true) { error("not started") })
    assertEquals(listOf("Anthropic", "OpenAI", "Google", "Google", "GitHub").map { Recipient.Company(it) }, listOf("claude", "codex", "gemini", "antigravity", "copilot").map { of(it) })
    assertEquals(Recipient.Service("OpenCode"), of("opencode", "OpenCode"))
    assertEquals(Recipient.Unknown("Grok Build"), of("grok", "Grok Build"))
    assertEquals(Recipient.Unknown("Cursor"), of("cursor", "Cursor"))
  }

  @Test
  fun `an added agent that only borrows a catalogue name or id is an added agent`() {
    for (id in listOf("custom:codex", "codex")) {
      val agent = AgentDefinition(id, "Codex", learnsModes = true, custom = CustomAgent(id, "Codex", listOf("/opt/other"))) { error("not started") }
      assertEquals(Recipient.Unknown("Codex"), recipientOf(agent))
    }
  }
}
