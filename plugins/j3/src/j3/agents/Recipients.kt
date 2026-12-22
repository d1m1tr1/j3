package j3.agents

/** Who gets the text that j3 gives to an agent, as j3 says it to the user. */
internal sealed interface Recipient {
  /** The company whose agent it is. */
  data class Company(val name: String) : Recipient

  /** The model service that the user chose in the agent [agentName]. */
  data class Service(val agentName: String) : Recipient

  /** An agent of which j3 does not know where it sends the text. */
  data class Unknown(val agentName: String) : Recipient
}

private val COMPANIES = mapOf("claude" to "Anthropic", "codex" to "OpenAI", "gemini" to "Google", "antigravity" to "Google", "copilot" to "GitHub")

/**
 * Who gets what goes to [agent]. Only an agent that j3 starts by its own definition has a company: one that the user
 * added can have any name, and its command can lead anywhere.
 */
internal fun recipientOf(agent: AgentDefinition): Recipient = when {
  agent.custom != null -> Recipient.Unknown(agent.name)
  agent.id == "opencode" -> Recipient.Service(agent.name)
  else -> COMPANIES[agent.id]?.let { Recipient.Company(it) } ?: Recipient.Unknown(agent.name)
}
